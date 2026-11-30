#!/usr/bin/env python3
"""Draws the demo's phone screens (mock/MockScript.kt): an Android Clock flow that sets a 7:00 AM alarm repeating
every day. Writes res/raw/demo_N.jpg (English) and res/raw-zh/demo_N.jpg (Chinese), same layout, so the tap points
in MockScript.kt fit both. Rerun after changing a screen: python3 android/tools/demo_frames.py (needs Pillow, macOS fonts).
Prints each tap point in 0-1000 of the frame."""
import math
import os
from PIL import Image, ImageDraw, ImageFont

W, H = 1080, 2340  # drawn at 2x, saved at 540x1170
OUT = os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "res")
LATIN = "/System/Library/Fonts/Helvetica.ttc"
CJK = "/System/Library/Fonts/Hiragino Sans GB.ttc"

TEXT = {
    "en": dict(clock="Clock", calendar="Calendar", settings="Settings", photos="Photos", calc="Calculator", maps="Maps",
               store="Play Store", files="Files", search="Search", date="Monday, December 1", alarm="Alarm",
               world="World clock", timer="Timer", stopwatch="Stopwatch", bedtime="Bedtime", weekdays="Mon, Tue, Wed, Thu, Fri",
               select="Select time", cancel="Cancel", ok="OK", repeat="Repeat", once="Once", every="Every day",
               monfri="Mon to Fri", custom="Custom", tomorrow="Tomorrow", in21="Alarm in 21 hours", label="Add label",
               days="SMTWTFS", am="AM", pm="PM"),
    "zh": dict(clock="时钟", calendar="日历", settings="设置", photos="相册", calc="计算器", maps="地图",
               store="应用商店", files="文件", search="搜索", date="12月1日 星期一", alarm="闹钟",
               world="世界时钟", timer="计时器", stopwatch="秒表", bedtime="就寝", weekdays="周一 至 周五",
               select="选择时间", cancel="取消", ok="确定", repeat="重复", once="只响一次", every="每天",
               monfri="周一至周五", custom="自定义", tomorrow="明天", in21="21 小时后响铃", label="添加标签",
               days="日一二三四五六", am="上午", pm="下午"),
}

BG = (248, 249, 255)
INK = (27, 27, 33)
MUTED = (96, 98, 110)
ACCENT = (64, 90, 200)
ACCENT_SOFT = (220, 226, 255)
CARD = (238, 240, 250)


def font(lang, size, bold=False):
    if lang == "zh":
        return ImageFont.truetype(CJK, size, index=1 if bold else 0)
    return ImageFont.truetype(LATIN, size, index=1 if bold else 0)


def centered(d, xy, text, f, fill):
    d.text(xy, text, font=f, fill=fill, anchor="mm")


def status_bar(d, lang, dark=False):
    c = (255, 255, 255) if dark else INK
    d.text((60, 52), "9:41", font=font("en", 40, True), fill=c, anchor="lm")
    d.rounded_rectangle((930, 36, 1000, 68), 8, outline=c, width=4)
    d.rectangle((936, 42, 985, 62), fill=c)
    for i in range(4):
        d.rectangle((850 + i * 16, 64 - i * 9 - 10, 860 + i * 16, 66), fill=c)


def nav_handle(d, dark=False):
    d.rounded_rectangle((420, 2290, 660, 2302), 6, fill=(255, 255, 255) if dark else (60, 60, 70))


def tap_point(x, y):
    return round(x / W * 1000), round(y / H * 1000)


ICON_COLORS = [(66, 103, 210), (219, 68, 55), (100, 110, 125), (244, 160, 0), (15, 157, 88), (52, 168, 83),
               (1, 135, 95), (66, 133, 244)]


def home(lang):
    t = TEXT[lang]
    img = Image.new("RGB", (W, H))
    d = ImageDraw.Draw(img)
    for y in range(H):  # wallpaper
        k = y / H
        d.line([(0, y), (W, y)], fill=(int(70 + 60 * k), int(90 + 30 * k), int(170 - 20 * k)))
    status_bar(d, lang, dark=True)
    d.text((80, 300), "9:41", font=font("en", 210), fill=(255, 255, 255), anchor="lm")
    d.text((86, 440), t["date"], font=font(lang, 46), fill=(235, 238, 255), anchor="lm")
    names = ["clock", "calendar", "settings", "photos", "calc", "maps", "store", "files"]
    taps = {}
    for i, n in enumerate(names):
        cx, cy = 175 + (i % 4) * 243, 1350 + (i // 4) * 270
        d.ellipse((cx - 78, cy - 78, cx + 78, cy + 78), fill=(255, 255, 255))
        d.ellipse((cx - 58, cy - 58, cx + 58, cy + 58), fill=ICON_COLORS[i])
        if n == "clock":
            d.ellipse((cx - 40, cy - 40, cx + 40, cy + 40), fill=(255, 255, 255))
            d.line((cx, cy, cx, cy - 28), fill=INK, width=7)
            d.line((cx, cy, cx + 22, cy + 8), fill=INK, width=7)
        centered(d, (cx, cy + 118), t[n], font(lang, 36), (255, 255, 255))
        taps[n] = (cx, cy)
    for i in range(4):  # dock
        cx = 175 + i * 243
        d.ellipse((cx - 78, 1960 - 78, cx + 78, 1960 + 78), fill=(255, 255, 255))
        d.ellipse((cx - 50, 1960 - 50, cx + 50, 1960 + 50), fill=ICON_COLORS[(i + 3) % 8])
    d.rounded_rectangle((70, 2110, 1010, 2230), 60, fill=(255, 255, 255))
    d.text((150, 2170), t["search"], font=font(lang, 44), fill=MUTED, anchor="lm")
    d.ellipse((92, 2140, 132, 2180), outline=MUTED, width=6)
    nav_handle(d, dark=True)
    return img, taps["clock"]


def clock_frame(lang, d, tab=0):
    t = TEXT[lang]
    d.rectangle((0, 0, W, H), fill=BG)
    status_bar(d, lang)
    d.text((60, 220), t["alarm"], font=font(lang, 84), fill=INK, anchor="lm")
    d.rectangle((0, 2070, W, H), fill=(236, 238, 248))
    tabs = ["alarm", "world", "timer", "stopwatch", "bedtime"]
    for i, n in enumerate(tabs):
        cx = 108 + i * 216
        if i == tab:
            d.rounded_rectangle((cx - 64, 2100, cx + 64, 2160), 30, fill=ACCENT_SOFT)
        d.ellipse((cx - 18, 2112, cx + 18, 2148), outline=INK if i == tab else MUTED, width=5)
        centered(d, (cx, 2200), t[n], font(lang, 30, i == tab), INK if i == tab else MUTED)
    nav_handle(d)


def alarm_card(d, lang, top, time, ampm, sub, on, expanded=False, repeat=None, all_days=False):
    t = TEXT[lang]
    bottom = top + (620 if expanded else 260)
    d.rounded_rectangle((40, top, 1040, bottom), 48, fill=CARD)
    d.text((90, top + 110), time, font=font("en", 120), fill=INK if on else MUTED, anchor="lm")
    tw = d.textlength(time, font=font("en", 120))
    d.text((100 + tw, top + 132), ampm, font=font(lang, 48), fill=INK if on else MUTED, anchor="lm")
    d.text((92, top + 205), sub, font=font(lang, 38), fill=MUTED, anchor="lm")
    # switch
    sx, sy = 900, top + 110
    d.rounded_rectangle((sx - 70, sy - 40, sx + 70, sy + 40), 40, fill=ACCENT if on else (200, 202, 212))
    kx = sx + 30 if on else sx - 30
    d.ellipse((kx - 30, sy - 30, kx + 30, sy + 30), fill=(255, 255, 255))
    taps = {}
    if expanded:
        days = t["days"]
        for i, ch in enumerate(days):
            cx = 130 + i * 136
            cy = top + 330
            if all_days:
                d.ellipse((cx - 50, cy - 50, cx + 50, cy + 50), fill=ACCENT)
                centered(d, (cx, cy), ch, font(lang, 40, True), (255, 255, 255))
            else:
                d.ellipse((cx - 50, cy - 50, cx + 50, cy + 50), outline=(180, 182, 195), width=4)
                centered(d, (cx, cy), ch, font(lang, 40), MUTED)
        ry = top + 470
        d.line((90, ry - 50, 990, ry - 50), fill=(220, 222, 232), width=2)
        d.text((92, ry + 10), t["repeat"], font=font(lang, 44), fill=INK, anchor="lm")
        d.text((990, ry + 10), repeat, font=font(lang, 44), fill=ACCENT, anchor="rm")
        d.text((92, ry + 100), t["label"], font=font(lang, 38), fill=MUTED, anchor="lm")
        taps["repeat"] = (540, ry + 10)
    return taps


def alarms(lang):
    t = TEXT[lang]
    img = Image.new("RGB", (W, H))
    d = ImageDraw.Draw(img)
    clock_frame(lang, d)
    alarm_card(d, lang, 330, "8:30", t["am"], t["weekdays"], on=False)
    fx, fy = 540, 1900
    d.rounded_rectangle((fx - 110, fy - 110, fx + 110, fy + 110), 56, fill=ACCENT_SOFT)
    d.line((fx - 42, fy, fx + 42, fy), fill=INK, width=10)
    d.line((fx, fy - 42, fx, fy + 42), fill=INK, width=10)
    return img, (fx, fy)


def picker(lang, hour):
    t = TEXT[lang]
    img, _ = alarms(lang)
    d = ImageDraw.Draw(img, "RGBA")
    d.rectangle((0, 0, W, H), fill=(0, 0, 0, 110))
    d.rounded_rectangle((70, 380, 1010, 1900), 56, fill=(244, 245, 252))
    d.text((140, 470), t["select"], font=font(lang, 38), fill=MUTED, anchor="lm")
    d.rounded_rectangle((140, 540, 440, 760), 24, fill=ACCENT_SOFT)
    centered(d, (290, 650), "%02d" % hour if hour else "12", font("en", 150), ACCENT)
    centered(d, (500, 640), ":", font("en", 150), INK)
    d.rounded_rectangle((560, 540, 860, 760), 24, fill=(228, 229, 238))
    centered(d, (710, 650), "00", font("en", 150), INK)
    d.rounded_rectangle((880, 540, 960, 646), 16, fill=ACCENT_SOFT, outline=(150, 152, 165), width=3)
    d.rounded_rectangle((880, 650, 960, 760), 16, outline=(150, 152, 165), width=3)
    centered(d, (920, 593), t["am"], font(lang, 30, True), INK)
    centered(d, (920, 705), t["pm"], font(lang, 30), MUTED)
    cx, cy, r = 540, 1240, 340
    d.ellipse((cx - r, cy - r, cx + r, cy + r), fill=(228, 229, 238))
    taps = {}
    sel = hour or 12
    for h in range(1, 13):
        a = math.radians(h * 30 - 90)
        hx, hy = cx + 265 * math.cos(a), cy + 265 * math.sin(a)
        if h == sel:
            d.line((cx, cy, hx, hy), fill=ACCENT, width=6)
            d.ellipse((cx - 12, cy - 12, cx + 12, cy + 12), fill=ACCENT)
            d.ellipse((hx - 58, hy - 58, hx + 58, hy + 58), fill=ACCENT)
        centered(d, (hx, hy), str(h), font("en", 50), (255, 255, 255) if h == sel else INK)
        taps[h] = (hx, hy)
    centered(d, (720, 1790), t["cancel"], font(lang, 44, True), ACCENT)
    centered(d, (900, 1790), t["ok"], font(lang, 44, True), ACCENT)
    taps["ok"] = (900, 1790)
    return img, taps


def new_alarm(lang, repeat_every):
    t = TEXT[lang]
    img = Image.new("RGB", (W, H))
    d = ImageDraw.Draw(img)
    clock_frame(lang, d)
    taps = alarm_card(d, lang, 330, "7:00", t["am"], t["in21"] if repeat_every else t["tomorrow"], on=True, expanded=True,
                      repeat=t["every"] if repeat_every else t["once"], all_days=repeat_every)
    alarm_card(d, lang, 990, "8:30", t["am"], t["weekdays"], on=False)
    return img, taps["repeat"]


def repeat_sheet(lang):
    t = TEXT[lang]
    img, _ = new_alarm(lang, False)
    d = ImageDraw.Draw(img, "RGBA")
    d.rectangle((0, 0, W, H), fill=(0, 0, 0, 110))
    d.rounded_rectangle((0, 1380, W, H + 60), 60, fill=(244, 245, 252))
    d.rounded_rectangle((490, 1410, 590, 1422), 6, fill=(170, 172, 185))
    d.text((80, 1500), t["repeat"], font=font(lang, 54, True), fill=INK, anchor="lm")
    taps = {}
    for i, k in enumerate(["once", "every", "monfri", "custom"]):
        y = 1640 + i * 150
        on = k == "once"
        d.ellipse((80, y - 30, 140, y + 30), outline=ACCENT if on else (150, 152, 165), width=6)
        if on:
            d.ellipse((96, y - 14, 124, y + 14), fill=ACCENT)
        d.text((180, y), t[k], font=font(lang, 46), fill=INK, anchor="lm")
        taps[k] = (400, y)
    nav_handle(d)
    return img, taps["every"]


def main():
    for lang, folder in (("en", "raw"), ("zh", "raw-zh")):
        out = os.path.join(OUT, folder)
        os.makedirs(out, exist_ok=True)
        frames = [home(lang), alarms(lang), (lambda r: (r[0], r[1][7]))(picker(lang, 0)),
                  (lambda r: (r[0], r[1]["ok"]))(picker(lang, 7)), new_alarm(lang, False), repeat_sheet(lang),
                  (new_alarm(lang, True)[0], None)]
        for i, (img, tap) in enumerate(frames, 1):
            img.resize((W // 2, H // 2), Image.LANCZOS).save(os.path.join(out, "demo_%d.jpg" % i), quality=78, optimize=True)
            if lang == "en":
                print(i, tap_point(*tap) if tap else "done")


if __name__ == "__main__":
    main()
