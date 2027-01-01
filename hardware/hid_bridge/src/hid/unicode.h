#pragma once
// Unicode Usage Page 0x10: one 16-bit array slot per report.
#include <stddef.h>
#include <stdint.h>
#include <string.h>

static inline bool unicode_header_space(char c) {
  return c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == '\v' || c == '\f';
}

// Skip the request ID and its separators, never payload whitespace. Also used to extract the ID.
static inline size_t unicode_command_start(const char *line, size_t size) {
  size_t at = 0;
  while (at < size && unicode_header_space(line[at])) ++at;
  while (at < size && !unicode_header_space(line[at])) ++at;
  while (at < size && unicode_header_space(line[at])) ++at;
  return at;
}

// Extract the leading request ID token [start, end) without reading past size.
// Returns false if missing or if the ID itself contains NUL.
static inline bool unicode_request_id(const char *line, size_t size, size_t *start, size_t *end) {
  size_t s = 0;
  while (s < size && unicode_header_space(line[s])) ++s;
  size_t e = s;
  while (e < size && !unicode_header_space(line[e])) {
    if (!line[e]) return false;
    ++e;
  }
  if (e == s) return false;
  *start = s;
  *end = e;
  return true;
}

// Payload offset in `<id> utype TEXT`, including size for empty text; size + 1 for another command.
// Accept header whitespace, but consume exactly one separator after utype: all remaining bytes are TEXT.
static inline size_t unicode_payload(const char *line, size_t size) {
  size_t at = unicode_command_start(line, size);
  if (size - at < 5 || memcmp(line + at, "utype", 5)) return size + 1;
  at += 5;
  if (at == size) return at;
  return unicode_header_space(line[at]) ? at + 1 : size + 1;
}

enum { UNICODE_REPORT_ID = 11, UNICODE_MAX_UNITS = 100, UNICODE_REPORT_MS = 10 };
#define HID_UNICODE_DESCRIPTOR(id) \
  0x05, 0x01, 0x09, 0x06, 0xA1, 0x01, 0x85, (id), \
  0x05, 0x10, 0x15, 0x00, 0x27, 0xFF, 0xFF, 0x00, 0x00, \
  0x19, 0x00, 0x2A, 0xFF, 0xFF, 0x75, 0x10, 0x95, 0x01, 0x81, 0x00, 0xC0

// C0 controls (U+0000..U+001F), DEL (U+007F) and C1 controls (U+0080..U+009F) are rejected;
// newlines and tabs should use `key enter` / `key tab` instead of raw Unicode HID units.
static inline bool unicode_is_control(uint32_t cp) {
  return cp < 0x20 || (cp >= 0x7F && cp <= 0x9F);
}

// Decode one scalar without reading past end. Reject overlongs, surrogates, C0/C1 control characters
// (including NUL and DEL), invalid continuations and values above U+10FFFF. No replacement or normalization.
static inline bool unicode_scalar(const uint8_t *s, size_t size, size_t *at, uint32_t *scalar) {
  if (*at >= size) return false;
  uint8_t lead = s[(*at)++];
  uint32_t cp;
  unsigned extra;
  if (lead < 0x80) { cp = lead; extra = 0; }
  else if (lead >= 0xC2 && lead <= 0xDF) { cp = lead & 0x1F; extra = 1; }
  else if (lead >= 0xE0 && lead <= 0xEF) { cp = lead & 0x0F; extra = 2; }
  else if (lead >= 0xF0 && lead <= 0xF4) { cp = lead & 7; extra = 3; }
  else return false;
  if (size - *at < extra) return false;
  for (unsigned i = 0; i < extra; ++i) {
    uint8_t c = s[(*at)++];
    if ((c & 0xC0) != 0x80) return false;
    cp = (cp << 6) | (c & 0x3F);
  }
  if (unicode_is_control(cp) || (extra == 1 && cp < 0x80) || (extra == 2 && cp < 0x800) ||
      (extra == 3 && cp < 0x10000) || cp > 0x10FFFF || (cp >= 0xD800 && cp <= 0xDFFF)) return false;
  *scalar = cp;
  return true;
}

enum UnicodeStop { UNICODE_OK, UNICODE_INVALID, UNICODE_TOO_LONG, UNICODE_BUDGET, UNICODE_SEND_FAILED };
struct UnicodeResult { UnicodeStop stop; unsigned sent, total; };

struct UnicodeNoBudget {
  bool operator()() const { return true; }
};

// Validate the entire UTF-8 payload and count UTF-16 code units without sending anything.
static inline UnicodeStop unicode_preflight(const uint8_t *s, size_t size, unsigned *total = nullptr) {
  size_t at = 0;
  uint32_t cp = 0;
  unsigned units = 0;
  if (!size) return UNICODE_INVALID;
  while (at < size) {
    if (!unicode_scalar(s, size, &at, &cp)) return UNICODE_INVALID;
    units += cp > 0xFFFF ? 2 : 1;
    if (units > UNICODE_MAX_UNITS) return UNICODE_TOO_LONG;
  }
  if (total) *total = units;
  return UNICODE_OK;
}

// Copy a command line into a fixed NUL-terminated buffer without turning an overlong or NUL-containing
// `utype` into valid shorter text. Preserves the length vs UTF-8 error; returns false only when the
// request header itself cannot fit or has an invalid ID (callers still reply instead of dropping).
static inline bool unicode_queue_line(const char *line, size_t n, char *out, size_t cap) {
  if (!cap) return false;
  size_t payload = unicode_payload(line, n);
  if (payload > n || (n < cap && !memchr(line, 0, n))) {
    size_t copy = n < cap - 1 ? n : cap - 1;
    memcpy(out, line, copy);
    out[copy] = 0;
    return true;
  }
  UnicodeStop verdict = memchr(line, 0, payload)
      ? UNICODE_INVALID
      : unicode_preflight(reinterpret_cast<const uint8_t *>(line + payload), n - payload);
  size_t idStart = 0, idEnd = 0;
  if (!unicode_request_id(line, payload, &idStart, &idEnd)) {
    out[0] = 0;
    return false;
  }
  const size_t idLen = idEnd - idStart;
  const char *verb = " utype ";
  const size_t verbLen = 7;
  const size_t bodyLen = verdict == UNICODE_TOO_LONG ? (UNICODE_MAX_UNITS + 1)
                       : verdict == UNICODE_OK ? (n - payload)
                       : 1;
  if (idLen + verbLen + bodyLen >= cap) {
    out[0] = 0;
    return false;
  }
  memcpy(out, line + idStart, idLen);
  memcpy(out + idLen, verb, verbLen);
  if (verdict == UNICODE_TOO_LONG) memset(out + idLen + verbLen, 'A', bodyLen);
  else if (verdict == UNICODE_OK) memcpy(out + idLen + verbLen, line + payload, bodyLen);
  else out[idLen + verbLen] = char(0xFF);
  out[idLen + verbLen + bodyLen] = 0;
  return true;
}

// Preflight the entire payload before sending anything. sent counts successfully submitted UTF-16 units,
// not receiver-confirmed characters; even sent==0 after a send failure is not safe to replay automatically.
// canStartScalar() is checked only before each scalar (never inside a surrogate pair or before final idle).
template <typename Send, typename CanStartScalar = UnicodeNoBudget>
UnicodeResult unicode_type(const uint8_t *s, size_t size, Send send,
                           CanStartScalar canStartScalar = CanStartScalar()) {
  UnicodeResult r = {UNICODE_OK, 0, 0};
  r.stop = unicode_preflight(s, size, &r.total);
  if (r.stop != UNICODE_OK) return r;
  // Start idle as well: a previous interrupted command may have left a unit held.
  if (!send(0)) { r.stop = UNICODE_SEND_FAILED; return r; }
  size_t at = 0;
  uint32_t cp = 0;
  uint16_t previous = 0;
  while (at < size) {
    if (!canStartScalar()) { r.stop = UNICODE_BUDGET; return r; }
    unicode_scalar(s, size, &at, &cp);  // validated above
    uint16_t units[2] = {static_cast<uint16_t>(cp), 0};
    unsigned count = 1;
    if (cp > 0xFFFF) {
      cp -= 0x10000;
      units[0] = 0xD800 | (cp >> 10);
      units[1] = 0xDC00 | (cp & 0x3FF);
      count = 2;
    }
    for (unsigned i = 0; i < count; ++i) {
      if ((units[i] == previous && !send(0)) || !send(units[i])) {
        r.stop = UNICODE_SEND_FAILED; return r;
      }
      previous = units[i];
      ++r.sent;
    }
  }
  if (!send(0)) r.stop = UNICODE_SEND_FAILED;
  return r;
}
