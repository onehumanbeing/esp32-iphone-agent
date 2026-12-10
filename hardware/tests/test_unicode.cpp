#include "../hid_bridge/src/hid/unicode.h"
#include <cassert>
#include <cstdio>
#include <string>
#include <vector>

static UnicodeResult record(const std::string &text, std::vector<uint16_t> &reports, int failAt = -1) {
  int calls = 0;
  return unicode_type(reinterpret_cast<const uint8_t *>(text.data()), text.size(), [&](uint16_t unit) {
    if (calls++ == failAt) return false;
    reports.push_back(unit);
    return true;
  });
}
static void invalid(const std::string &text) {
  std::vector<uint16_t> reports;
  assert(record(text, reports).stop == UNICODE_INVALID && reports.empty());
}
int main() {
  const uint8_t desc[] = {HID_UNICODE_DESCRIPTOR(UNICODE_REPORT_ID)};
  static_assert(sizeof desc == 29, "one-slot Unicode descriptor");
  assert(desc[7] == 11 && desc[9] == 0x10 && desc[12] == 0x27);
  assert(desc[22] == 0x75 && desc[23] == 16 && desc[25] == 1 && desc[27] == 0);
  std::vector<uint16_t> reports;
  auto r = record(u8"好好 A🥹👩🏻‍💻  ", reports);
  const std::vector<uint16_t> expected = {0, 0x597D, 0, 0x597D, 32, 65, 0xD83E, 0xDD79,
    0xD83D, 0xDC69, 0xD83C, 0xDFFB, 0x200D, 0xD83D, 0xDCBB, 32, 0, 32, 0};
  assert(r.stop == UNICODE_OK && r.total == 15 && r.sent == 15 && reports == expected);
  // Every possible send failure, including initial idle, a duplicate separator, surrogate half and final idle.
  for (size_t i = 0; i < expected.size(); ++i) {
    reports.clear();
    r = record(u8"好好 A🥹👩🏻‍💻  ", reports, i);
    assert(r.stop == UNICODE_SEND_FAILED && r.total == 15 && reports.size() == i);
    unsigned sent = 0;
    for (uint16_t unit : reports) if (unit) ++sent;
    assert(r.sent == sent);
  }
  invalid(""); invalid(std::string("A\0B", 3)); invalid("ok\xFF"); invalid("\x80");
  invalid("\xC0\x80"); invalid("\xC1\xBF"); invalid("\xE0\x80\x80");
  invalid("\xED\xA0\x80"); invalid("\xED\xBF\xBF"); invalid("\xF0\x80\x80\x80");
  invalid("\xF4\x90\x80\x80"); invalid("\xF5\x80\x80\x80"); invalid("\xF8");
  invalid("\xC2"); invalid("\xE4\xB8"); invalid("\xF0\x9F\xA5"); invalid("\xE4x\x80");
  reports.clear();
  assert(record(std::string(100, 'A'), reports).stop == UNICODE_OK && reports.size() == 201);
  reports.clear();
  assert(record(std::string(101, 'A'), reports).stop == UNICODE_TOO_LONG && reports.empty());
  std::string emoji;
  for (int i = 0; i < 50; ++i) emoji += u8"🥹";
  assert(record(emoji, reports).total == 100);
  reports.clear();
  assert(record(emoji + "A", reports).stop == UNICODE_TOO_LONG && reports.empty());
  reports.clear();
  assert(record("\n\r\t", reports).stop == UNICODE_OK);
  assert((reports == std::vector<uint16_t>{0, 10, 13, 9, 0}));
  // Exhaust every legal scalar: UTF-8 decoding boundaries and supplementary UTF-16 reconstruction.
  for (uint32_t cp = 1; cp <= 0x10FFFF; ++cp) {
    if (cp >= 0xD800 && cp <= 0xDFFF) continue;
    uint8_t bytes[4]; size_t n;
    if (cp < 0x80) { n = 1; bytes[0] = cp; }
    else if (cp < 0x800) { n = 2; bytes[0] = 0xC0 | (cp >> 6); bytes[1] = 0x80 | (cp & 63); }
    else if (cp < 0x10000) {
      n = 3; bytes[0] = 0xE0 | (cp >> 12); bytes[1] = 0x80 | ((cp >> 6) & 63); bytes[2] = 0x80 | (cp & 63);
    } else {
      n = 4; bytes[0] = 0xF0 | (cp >> 18); bytes[1] = 0x80 | ((cp >> 12) & 63);
      bytes[2] = 0x80 | ((cp >> 6) & 63); bytes[3] = 0x80 | (cp & 63);
    }
    size_t at = 0; uint32_t decoded = 0;
    assert(unicode_scalar(bytes, n, &at, &decoded) && decoded == cp && at == n);
    reports.clear();
    r = record(std::string(reinterpret_cast<char *>(bytes), n), reports);
    assert(r.stop == UNICODE_OK && r.sent == (cp > 0xFFFF ? 2u : 1u));
    uint32_t actual = reports[1];
    if (cp > 0xFFFF) actual = 0x10000 + ((actual - 0xD800) << 10) + reports[2] - 0xDC00;
    assert(actual == cp && reports.front() == 0 && reports.back() == 0);
  }
  assert(unicode_payload("42 utype  hi  ", 14) == 9);
  assert(unicode_payload("42 type hi", 10) == 10);
  assert(unicode_payload("", 0) == 0);
  puts("Unicode: all 1,112,063 non-NUL scalars, invalid UTF-8, 100-unit bounds, report/failure sequences passed");
}
