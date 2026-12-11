#include "unicode.h"

#include <string.h>

static int fail(size_t *at, size_t i, int why) {
  *at = i;
  return why;
}

int uni_utf16(const char *s, size_t len, uint16_t *out, int max, size_t *at) {
  const uint8_t *p = (const uint8_t *)s;
  int n = 0;
  for (size_t i = 0; i < len;) {
    uint8_t b = p[i];
    uint32_t cp, min;
    size_t extra;
    if (b < 0x80) cp = b, extra = 0, min = 0;
    else if (b >= 0xC2 && b <= 0xDF) cp = b & 0x1F, extra = 1, min = 0x80;
    else if (b >= 0xE0 && b <= 0xEF) cp = b & 0x0F, extra = 2, min = 0x800;
    else if (b >= 0xF0 && b <= 0xF4) cp = b & 0x07, extra = 3, min = 0x10000;
    else return fail(at, i, UNI_BAD_UTF8);  // a continuation byte, an overlong lead (C0, C1) or beyond U+10FFFF
    if (extra >= len - i) return fail(at, i, UNI_BAD_UTF8);  // cut off
    for (size_t k = 1; k <= extra; k++) {
      if ((p[i + k] & 0xC0) != 0x80) return fail(at, i, UNI_BAD_UTF8);
      cp = cp << 6 | (p[i + k] & 0x3F);
    }
    if (cp < min || (cp >= 0xD800 && cp <= 0xDFFF) || cp > 0x10FFFF) return fail(at, i, UNI_BAD_UTF8);
    if (cp < 0x20 || (cp >= 0x7F && cp <= 0x9F)) return fail(at, i, UNI_CONTROL);
    int need = cp >= 0x10000 ? 2 : 1;
    if (n + need > max) return fail(at, i, UNI_TOO_LONG);
    if (cp >= 0x10000) {
      cp -= 0x10000;
      out[n++] = (uint16_t)(0xD800 | cp >> 10);
      out[n++] = (uint16_t)(0xDC00 | (cp & 0x3FF));
    } else {
      out[n++] = (uint16_t)cp;
    }
    i += extra + 1;
  }
  return n;
}

int uni_line(const char *line, size_t len) {
  size_t i = 0;
  while (i < len && line[i] != ' ') i++;  // the request id
  return i > 0 && len - i >= 7 && !memcmp(line + i, " utype ", 7);
}
