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
static UnicodeResult recordBudget(const std::string &text, std::vector<uint16_t> &reports,
                                  int budgetAfterReports, int failAt = -1) {
  int calls = 0;
  return unicode_type(
      reinterpret_cast<const uint8_t *>(text.data()), text.size(),
      [&](uint16_t unit) {
        if (calls == failAt) return false;
        ++calls;
        reports.push_back(unit);
        return true;
      },
      [&]() { return calls < budgetAfterReports; });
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
  // C0/C1 control characters and DEL are rejected (use `key enter`/`key tab`); NBSP (U+00A0) is accepted.
  invalid("\n"); invalid("\r"); invalid("\t"); invalid("\n\r\t");
  invalid("a\nb"); invalid("a\tb"); invalid("\x1F"); invalid("ab\x7F");
  invalid("\xC2\x80"); invalid("\xC2\x85"); invalid("\xC2\x9F");
  reports.clear();
  assert(record("\xC2\xA0", reports).stop == UNICODE_OK);
  assert((reports == std::vector<uint16_t>{0, 0x00A0, 0}));

  // Budget checks happen only before each scalar, so budget expiry never splits a surrogate pair.
  reports.clear();
  r = recordBudget(u8"A🥹B", reports, 3);  // expires right after high surrogate 0xD83E (reports: 0, 'A', 0xD83E)
  assert(r.stop == UNICODE_BUDGET && r.sent == 3 && r.total == 4);
  assert((reports == std::vector<uint16_t>{0, 'A', 0xD83E, 0xDD79}));
  reports.clear();
  r = recordBudget(u8"A🥹", reports, 3);  // last scalar finishes its low surrogate and final idle
  assert(r.stop == UNICODE_OK && r.sent == 3 && r.total == 3);
  assert((reports == std::vector<uint16_t>{0, 'A', 0xD83E, 0xDD79, 0}));
  reports.clear();
  r = recordBudget(u8"🥹B", reports, 1);  // expires right after initial idle, before first scalar
  assert(r.stop == UNICODE_BUDGET && r.sent == 0 && r.total == 3);
  assert((reports == std::vector<uint16_t>{0}));
  reports.clear();
  r = recordBudget("AA", reports, 3);  // expires after duplicate-separator 0, still completes second 'A' + idle
  assert(r.stop == UNICODE_OK && r.sent == 2 && r.total == 2);
  assert((reports == std::vector<uint16_t>{0, 'A', 0, 'A', 0}));
  reports.clear();
  r = recordBudget(u8"A🥹B", reports, 100, 3);  // transport failure on low surrogate still stops immediately
  assert(r.stop == UNICODE_SEND_FAILED && r.sent == 2 && r.total == 4);
  assert((reports == std::vector<uint16_t>{0, 'A', 0xD83E}));

  // Exhaust every scalar: C0/C1/DEL rejected, all other non-surrogate scalars decoded and reconstructed.
  for (uint32_t cp = 0; cp <= 0x10FFFF; ++cp) {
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
    if (cp < 0x20 || (cp >= 0x7F && cp <= 0x9F)) {
      assert(!unicode_scalar(bytes, n, &at, &decoded));
      reports.clear();
      assert(record(std::string(reinterpret_cast<char *>(bytes), n), reports).stop == UNICODE_INVALID && reports.empty());
      continue;
    }
    assert(unicode_scalar(bytes, n, &at, &decoded) && decoded == cp && at == n);
    reports.clear();
    r = record(std::string(reinterpret_cast<char *>(bytes), n), reports);
    assert(r.stop == UNICODE_OK && r.sent == (cp > 0xFFFF ? 2u : 1u));
    uint32_t actual = reports[1];
    if (cp > 0xFFFF) actual = 0x10000 + ((actual - 0xD800) << 10) + reports[2] - 0xDC00;
    assert(actual == cp && reports.front() == 0 && reports.back() == 0);
  }
  // Every entry point uses the same header/payload offsets. Only one separator belongs to utype.
  for (const std::string &header : {"1 ", "1  ", "1\t", "1 \t  ", " \t1\t "}) {
    for (const std::string &separator : {" ", "\t"}) {
      for (const std::string &text : {"A", " A", "A  ", "  A  ", "\t A \t", "", " "}) {
        std::string line = header + "utype" + separator + text;
        size_t payload = unicode_payload(line.data(), line.size());
        assert(payload == header.size() + 5 + separator.size());
        assert(line.substr(payload) == text);
        assert(unicode_command_start(line.data(), line.size()) == header.size());
        reports.clear();
        auto result = record(line.substr(payload), reports);
        bool expectInvalid = text.empty() || text.find('\t') != std::string::npos;
        assert(result.stop == (expectInvalid ? UNICODE_INVALID : UNICODE_OK));
        if (!expectInvalid) {
          assert(result.sent == text.size());
          std::vector<uint16_t> actual;
          for (uint16_t unit : reports) if (unit) actual.push_back(unit);
          assert(actual == std::vector<uint16_t>(text.begin(), text.end()));
        } else {
          assert(reports.empty());
        }
      }
      const std::string nul = header + "utype" + separator + std::string("A\0B", 3);
      size_t payload = unicode_payload(nul.data(), nul.size());
      assert(payload < nul.size() && nul.substr(payload) == std::string("A\0B", 3));
      reports.clear();
      assert(record(nul.substr(payload), reports).stop == UNICODE_INVALID && reports.empty());
      const std::string tooLong = header + "utype" + separator + std::string(101, 'A');
      reports.clear();
      assert(record(tooLong.substr(unicode_payload(tooLong.data(), tooLong.size())), reports).stop ==
             UNICODE_TOO_LONG && reports.empty());
    }
    const std::string empty = header + "utype";
    assert(unicode_payload(empty.data(), empty.size()) == empty.size());
  }
  for (const std::string &other : {"", "42 type hi", "1 utypeX A", "1 utyp A", "utype A", "1", "1 \t"})
    assert(unicode_payload(other.data(), other.size()) > other.size());
  assert(unicode_payload("42 utype  hi  ", 14) == 9);

  // Command queue normalization (ble_push_cmd): keep length vs UTF-8 errors and never drop overlong headers.
  char queued[511];
  auto queueAndClassify = [&](const std::string &wire) {
    memset(queued, 0xCC, sizeof queued);
    bool ok = unicode_queue_line(wire.data(), wire.size(), queued, sizeof queued);
    return ok;
  };
  // Overlong valid UTF-8 utype (> 510 B) becomes UNICODE_TOO_LONG, never UNICODE_INVALID.
  const std::string overAscii = "42 utype " + std::string(520, 'a');
  assert(queueAndClassify(overAscii));
  std::string q(queued);
  assert(q.rfind("42 utype ", 0) == 0);
  reports.clear();
  assert(record(q.substr(unicode_payload(q.data(), q.size())), reports).stop == UNICODE_TOO_LONG && reports.empty());

  std::string overCjk = "7 utype ";
  for (int i = 0; i < 180; ++i) overCjk += u8"好";  // 548 bytes > 511
  assert(queueAndClassify(overCjk));
  q = queued;
  assert(q.rfind("7 utype ", 0) == 0);
  reports.clear();
  assert(record(q.substr(unicode_payload(q.data(), q.size())), reports).stop == UNICODE_TOO_LONG && reports.empty());

  // NUL, control characters or invalid UTF-8 inside the first 100 units still classify as UNICODE_INVALID when overlong.
  const std::string overNul = "9 utype " + std::string(10, 'x') + std::string("\0", 1) + std::string(520, 'y');
  assert(queueAndClassify(overNul));
  q = queued;
  assert(q.rfind("9 utype ", 0) == 0);
  reports.clear();
  assert(record(q.substr(unicode_payload(q.data(), q.size())), reports).stop == UNICODE_INVALID && reports.empty());

  const std::string overCtrl = "9 utype " + std::string(10, 'x') + "\n" + std::string(520, 'y');
  assert(queueAndClassify(overCtrl));
  q = queued;
  assert(q.rfind("9 utype ", 0) == 0);
  reports.clear();
  assert(record(q.substr(unicode_payload(q.data(), q.size())), reports).stop == UNICODE_INVALID && reports.empty());

  const std::string shortNul = "9 utype " + std::string("A\0B", 3);
  assert(queueAndClassify(shortNul));
  q = queued;
  reports.clear();
  assert(record(q.substr(unicode_payload(q.data(), q.size())), reports).stop == UNICODE_INVALID && reports.empty());

  // Excessive header whitespace that pushes payload past buffer still keeps ID + exact error/text instead of dropping.
  const std::string paddedLong = std::string(505, ' ') + "12 utype " + std::string(101, 'b');
  assert(queueAndClassify(paddedLong));
  q = queued;
  assert(q.rfind("12 utype ", 0) == 0);
  reports.clear();
  assert(record(q.substr(unicode_payload(q.data(), q.size())), reports).stop == UNICODE_TOO_LONG && reports.empty());

  const std::string paddedOk = std::string(505, ' ') + "12 utype hi";
  assert(queueAndClassify(paddedOk));
  assert(std::string(queued) == "12 utype hi");

  // Header whose ID itself cannot fit or contains NUL returns false with empty buffer so caller replies with an error.
  const std::string hugeIdShortText = std::string(505, '1') + " utype hi";
  assert(!queueAndClassify(hugeIdShortText) && queued[0] == 0);
  const std::string hugeIdLongText = std::string(450, '1') + " utype " + std::string(101, 'a');
  assert(!queueAndClassify(hugeIdLongText) && queued[0] == 0);
  const std::string nulId = std::string("1\0", 2) + " utype hi";
  assert(!queueAndClassify(nulId) && queued[0] == 0);

  // Leading request ID extraction used by both serial overflow replies and command normalization.
  size_t idStart = 0, idEnd = 0;
  assert(unicode_request_id("  42\tutype hi", 13, &idStart, &idEnd) && idStart == 2 && idEnd == 4);
  assert(!unicode_request_id("   ", 3, &idStart, &idEnd));
  assert(!unicode_request_id("1\0a hi", 6, &idStart, &idEnd));
  puts("Unicode: all scalars (C0/C1 rejected, NBSP accepted), invalid UTF-8, 100-unit bounds, budget surrogate safety, queue normalization & failure sequences passed");
}
