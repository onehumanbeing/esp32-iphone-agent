#pragma once

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

// `utype TEXT`: the text (UTF-8) as the UTF-16 code units the HID Unicode page (0x10) sends, one per report
// (unicode_hid.h). iOS puts each character straight into the focused field, past the keyboard layout and the
// IME, so Japanese, Chinese and emoji need neither the clipboard nor pinyin (#277, #279). A character outside
// the BMP is its surrogate pair, two reports. Host-tested.

// At most 100 units in one command, so a text fits TYPE_BUDGET_MS (type_budget.h) with room to spare: a unit is a
// report and 10 ms, two when it repeats the one before (a 0 goes between), about 2 s for 100 equal ones. The app
// sends longer texts in pieces.
enum { UNI_MAX_UNITS = 100 };

enum { UNI_BAD_UTF8 = -1, UNI_CONTROL = -2, UNI_TOO_LONG = -3 };

// The whole of s (len bytes), checked before anything is sent: the number of units written to out (at most max),
// or UNI_BAD_UTF8 (malformed, overlong, a surrogate, above U+10FFFF), UNI_CONTROL (a C0 or C1 control character
// or DEL: a line break is `key enter`) or UNI_TOO_LONG, with *at the byte offset of the character at fault.
int uni_utf16(const char *s, size_t len, uint16_t *out, int max, size_t *at);

// 1 if line (len bytes) is `<id> utype TEXT`. The command lines are trimmed before they are read, which would drop
// the spaces at the end of TEXT; such a line keeps them (only a serial line's CR is taken off).
int uni_line(const char *line, size_t len);

#ifdef __cplusplus
}
#endif
