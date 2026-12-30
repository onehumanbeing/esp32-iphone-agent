// CLI link over USB serial, see cli_usb.h. This file's task reads USB serial: records go to cli_on_frame() (as the
// Wi-Fi link's task does), text lines to a queue the loop reads. Writes (records and text) go out under one lock,
// so a log line can never land inside a video record.
#include "cli_usb.h"
#include <esp_heap_caps.h>
#include "cli_link.h"

const size_t RX_FRAME_MAX = 600;  // largest frame from the computer (cli_link.cpp's RX_CAP + seal), as Wi-Fi
const size_t TEXT_LINE_MAX = 512;
const uint8_t MAGIC0 = 0xA5, MAGIC1 = 0x5A;

struct TextLine {
  bool overflow;
  char text[TEXT_LINE_MAX];
};

static SemaphoreHandle_t lock;
static QueueHandle_t lines;
static uint8_t *rx, *tx;
static volatile bool up;
static volatile uint32_t lastFrame, winStart, winBytes, kbps;

static void reader(void *) {
  enum { TEXT, M1, LEN0, LEN1, BODY } st = TEXT;
  TextLine item{};
  size_t lineLen = 0, n = 0, got = 0;
  for (;;) {
    if (up && !Serial) {  // the computer closed the port (DTR down): its session ends like a disconnect
      up = false;
      cli_reset(CLI_USB_SLOT);
    }
    int c = Serial.read();
    if (c < 0) { vTaskDelay(1); continue; }
    switch (st) {
      case TEXT:
        if (item.overflow) {
          if (c == '\n') {
            item.text[lineLen] = 0;
            xQueueSend(lines, &item, 0);  // deliver the prefix with overflow=true so the loop replies with an error
            item.overflow = false;
            lineLen = 0;
          }
          break;  // discard the rest of the overlong line, including any frame magic, through its newline
        }
        if (c == MAGIC0 && lineLen == 0) { st = M1; break; }
        if (c == '\n') {
          item.text[lineLen] = 0;
          xQueueSend(lines, &item, 0);  // full: the loop is busy, the line is lost as a typed one would be
          lineLen = 0;
        } else if (lineLen < TEXT_LINE_MAX - 1) item.text[lineLen++] = c ? (char)c : char(0xFF);  // reject NUL, don't truncate text
        else item.overflow = true;
        break;
      case M1: st = c == MAGIC1 ? LEN0 : TEXT; break;
      case LEN0: n = c; st = LEN1; break;
      case LEN1:
        n |= c << 8;
        got = 0;
        st = n && n <= RX_FRAME_MAX ? BODY : TEXT;
        break;
      case BODY:
        rx[got++] = (uint8_t)c;
        if (got == n) {
          up = true;
          lastFrame = millis();
          cli_on_frame(CLI_USB_SLOT, rx, n);
          st = TEXT;
        }
        break;
    }
  }
}

bool cli_usb_begin() {
  lock = xSemaphoreCreateMutex();
  lines = xQueueCreate(4, sizeof(TextLine));
  rx = (uint8_t *)heap_caps_malloc(RX_FRAME_MAX + 4 + CLI_USB_MTU, MALLOC_CAP_SPIRAM);
  if (!rx) rx = (uint8_t *)malloc(RX_FRAME_MAX + 4 + CLI_USB_MTU);
  if (!lock || !lines || !rx) return false;
  tx = rx + RX_FRAME_MAX;
  // No Serial.setRxBufferSize() here: USB is up by now, and swapping the RX queue under the USB task races it
  // (the core deletes the live queue), besides costing 4 KB of internal RAM. Frames to the board are small.
  return xTaskCreatePinnedToCore(reader, "cli_usb", 4096, NULL, 3, NULL, 1) == pdPASS;
}

bool cli_usb_up() { return up && Serial; }
bool cli_usb_active() { return cli_usb_up() && cli_known(CLI_USB_SLOT); }

bool cli_usb_send(const uint8_t *p, size_t n) {
  if (n > CLI_USB_MTU || !cli_usb_up()) return false;
  xSemaphoreTake(lock, portMAX_DELAY);
  tx[0] = MAGIC0;
  tx[1] = MAGIC1;
  tx[2] = (uint8_t)n;
  tx[3] = (uint8_t)(n >> 8);
  memcpy(tx + 4, p, n);
  bool ok = Serial.write(tx, n + 4) == n + 4;  // the CDC driver waits for room (its TX timeout) if the host is slow
  xSemaphoreGive(lock);
  if (ok) {
    uint32_t now = millis();
    winBytes += n + 4;
    if (now - winStart >= 1000) {
      kbps = winBytes * 8 / (now - winStart);
      winBytes = 0;
      winStart = now;
    }
  }
  return ok;
}

void cli_usb_drop() { cli_reset(CLI_USB_SLOT); }
uint32_t cli_usb_kbps() { return millis() - winStart > 2000 ? 0 : kbps; }

bool cli_usb_line(String &line, bool *overflow) {
  TextLine item;
  if (!lines || xQueueReceive(lines, &item, 0) != pdTRUE) return false;
  line = item.text;
  if (overflow) *overflow = item.overflow;
  return true;
}

void cli_usb_print(const String &text) {
  if (!lock) { Serial.println(text); return; }  // before cli_usb_begin (setup's first lines)
  if (cli_usb_active()) return;
  xSemaphoreTake(lock, portMAX_DELAY);
  Serial.println(text);
  xSemaphoreGive(lock);
}
