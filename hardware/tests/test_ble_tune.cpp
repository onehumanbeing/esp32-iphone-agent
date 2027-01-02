#include <assert.h>
#include <stdio.h>
#include SLOTS_H

int main() {
  // A bonded phone's link is tuned after its encryption, a new one as it connects; a bonded one that never encrypts
  // is tuned after TUNE_LATE_MS, never while a security procedure runs.
  assert(ble_tune_at_connect(false) && !ble_tune_at_connect(true));
  assert(!ble_tune_late(0, false) && !ble_tune_late(TUNE_LATE_MS - 1, false));
  assert(ble_tune_late(TUNE_LATE_MS, false) && !ble_tune_late(TUNE_LATE_MS * 10, true));
  puts("ble_tune: ok (" SLOTS_H ")");
  return 0;
}
