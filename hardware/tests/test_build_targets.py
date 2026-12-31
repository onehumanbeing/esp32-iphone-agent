"""Check board and transport selection, separate build outputs and build-only BLE targets."""
import os
from pathlib import Path
import subprocess
import tempfile
import sys

hardware = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(hardware / "tools"))
from usb_ota_image import is_ota_app, is_usb_app

flash = hardware / "flash.sh"
with tempfile.TemporaryDirectory() as directory:
    cli = Path(directory) / "arduino-cli"
    cli.write_text('#!/bin/sh\nprintf "%s\\n" "$@"\n')
    cli.chmod(0o755)
    for options in ([], ["--dual-hid"], ["--usb-only"], ["--abs"], ["--debug"], ["--ble-hid"], ["--note4"], ["--debug", "--note4"], ["--name", "Lab1", "--ble-hid"],
                    ["--ble-hid", "--note4"], ["--note4", "--ble-hid"], ["--stopwatch"], ["--ble-hid", "--stopwatch"],
                    ["--debug", "--stopwatch"],
                    ["--flash-16m"], ["--usb-only", "--flash-16m"], ["--ble-hid", "--flash-16m"],
                    ["--note4", "--flash-16m"], ["--stopwatch", "--flash-16m"]):
        note4 = "--note4" in options
        stopwatch = "--stopwatch" in options
        flash_16m = "--flash-16m" in options
        ble = note4 or stopwatch or "--ble-hid" in options
        usb_only = "--usb-only" in options or "--abs" in options
        dual = not ble and not usb_only  # the default: USB and BLE HID in one image
        size = "16M" if note4 or stopwatch or flash_16m else "8M"
        result = subprocess.run(
            ["bash", str(flash), *options, "--build-only"],
            env={**os.environ, "PATH": directory + os.pathsep + os.environ["PATH"]},
            capture_output=True, text=True, check=True,
        )
        arguments = result.stdout.splitlines()
        assert arguments.count("compile") == 1 and "upload" not in arguments
        partition = "app3M_fat9M_16MB" if size == "16M" else "default_8MB"
        assert f"FlashSize={size},PSRAM=opi,PartitionScheme={partition}" in arguments[2]
        assert arguments[2].startswith("esp32:esp32:esp32s3:USBMode=default,CDCOnBoot=cdc,")
        assert "-include " in result.stdout and "nimble_cfg.h" in result.stdout
        assert "-Wl,--wrap=tinyusb_init" in result.stdout  # the USB identity, usb_id.cpp
        assert ("-DZECTRIX_NOTE4=1" in result.stdout) == ("--note4" in options)
        assert ("-DM5_STOPWATCH=1" in result.stdout) == stopwatch
        assert ("-DHID_TRANSPORT_BLE=1" in result.stdout) == (ble or dual)
        assert ("-DHID_DUAL=1" in result.stdout) == dual
        deprecated = [o for o in ("--ble-hid", "--abs") if o in options]
        assert all(f"warning: {o} is deprecated" in result.stderr for o in deprecated)
        assert ("deprecated" in result.stderr) == bool(deprecated)
        assert ("-DBOARD_NAME=Lab1" in result.stdout) == ("--name" in options)
        assert "BOARD_NAME_RESET" not in result.stdout  # a build-only image keeps the name the board has
        assert ("-DABS_POINTER=1" in result.stdout) == ("--abs" in options)
        assert ("-DDEBUG_SERIAL=1" in result.stdout) == ("--debug" in options)
        output = ("build/note4" if note4 else "build/stopwatch" if stopwatch else "build/ble-hid" if ble
                  else "build/usb-only" if usb_only else "build")
        if flash_16m and not note4 and not stopwatch:
            output = "build/flash-16m" if output == "build" else f"{output}-16m"
        assert arguments[arguments.index("--output-dir") + 1] == output
    for target in ("--ble-hid", "--note4", "--stopwatch"):
        for flags in (["--abs", target], [target, "--abs"]):
            refused = subprocess.run([str(flash), *flags, "--build-only"], capture_output=True,
                                     env={**os.environ, "PATH": directory + os.pathsep + os.environ["PATH"]})
            assert refused.returncode != 0 and b"--abs requires USB HID" in refused.stderr and not refused.stdout
    env = {**os.environ, "PATH": directory + os.pathsep + os.environ["PATH"]}
    # --dual-hid is the default now; it still refuses another target
    for other in ("--ble-hid", "--note4", "--stopwatch", "--abs", "--usb-only"):
        refused = subprocess.run(["bash", str(flash), "--dual-hid", other, "--build-only"], env=env, capture_output=True)
        assert refused.returncode != 0 and b"--dual-hid is the default image" in refused.stderr and not refused.stdout
    for other in ("--ble-hid", "--note4", "--stopwatch"):
        refused = subprocess.run(["bash", str(flash), "--usb-only", other, "--build-only"], env=env, capture_output=True)
        assert refused.returncode != 0 and b"--usb-only cannot be combined" in refused.stderr and not refused.stdout
    # --crash-test: build only, and only for the images that take OTA updates (they roll back)
    for flags in ([], ["--usb-only"], ["--stopwatch"]):
        crash = subprocess.run(["bash", str(flash), *flags, "--crash-test", "--build-only"], env=env,
                               capture_output=True, text=True, check=True)
        assert "-DOTA_CRASH_TEST=1" in crash.stdout and "upload" not in crash.stdout.splitlines()
    for flags in (["--crash-test"], ["--crash-test", "/dev/cu.usbmodem1"]):
        refused = subprocess.run(["bash", str(flash), *flags], env=env, capture_output=True)
        assert refused.returncode != 0 and b"needs --build-only" in refused.stderr and not refused.stdout
    for other in ("--ble-hid", "--note4"):
        refused = subprocess.run(["bash", str(flash), other, "--crash-test", "--build-only"], env=env, capture_output=True)
        assert refused.returncode != 0 and b"take no OTA updates" in refused.stderr
        assert not refused.stdout
    for flags in (["--note4", "--stopwatch"], ["--stopwatch", "--note4"]):
        refused = subprocess.run(["bash", str(flash), *flags, "--build-only"], env=env, capture_output=True)
        assert refused.returncode != 0 and b"different boards" in refused.stderr and not refused.stdout
    for args in [["--note4"], ["--ble-hid"], ["--stopwatch"], ["--stopwatch", "/dev/cu.usbmodem1"], ["--note-4", "--build-only"]]:
        refused = subprocess.run(["bash", str(flash), *args], capture_output=True,
                                 env={**os.environ, "PATH": directory + os.pathsep + os.environ["PATH"]})
        assert refused.returncode != 0 and b"compile" not in refused.stdout and b"upload" not in refused.stdout
    android_build = hardware.parent / "android" / "firmware" / "build.sh"
    if android_build.exists():
        for options in ([], ["--debug"], ["--flash-16m"], ["--flash-16m", "--debug"]):
            flash_16m = "--flash-16m" in options
            result = subprocess.run(["bash", str(android_build), *options], env=env, capture_output=True, text=True, check=True)
            arguments = result.stdout.splitlines()
            assert arguments.count("compile") == 1 and "upload" not in arguments
            size = "16M" if flash_16m else "8M"
            partition = "app3M_fat9M_16MB" if flash_16m else "default_8MB"
            assert f"FlashSize={size},PSRAM=opi,PartitionScheme={partition}" in arguments[2]
            assert ("-DDEBUG_SERIAL=1" in result.stdout) == ("--debug" in options)
            assert "-DHID_TRANSPORT_BLE=1" in result.stdout and "-DABS_POINTER=1" in result.stdout
            assert arguments[arguments.index("--output-dir") + 1] == ("build/flash-16m" if flash_16m else "build")
            want_hint = ("built: build/flash-16m/ (to flash, run ./build.sh --flash-16m <port>)"
                         if flash_16m else "built: build/ (to flash, run ./build.sh <port>)")
            assert arguments[-1] == want_hint, arguments[-1]
        refused = subprocess.run(["bash", str(android_build), "--unknown"], env=env, capture_output=True)
        assert refused.returncode != 0 and b"compile" not in refused.stdout

image = bytearray(304)
image[0], image[3], image[12] = 0xe9, 0x3f, 9
image[32:36] = bytes.fromhex("3254cdab")
image[80:112] = b"arduino-lib-builder".ljust(32, b"\0")
assert is_usb_app(image)
image[80] = ord("X")
assert not is_usb_app(image)
image[80] = ord("a")
image[288:304] = b"ESPA:usb-8m".ljust(16, b"\0")
assert is_usb_app(image)
for target in (b"ESPA:ble-8m", b"ESPA:note4-ble", b"ESPA:dual-8m", b"ESPA:stopwatch", b"ESPA:unknown", b"ESPA:"):
    image[288:304] = target.ljust(16, b"\0")
    assert not is_usb_app(image)
assert not is_usb_app(image[:300])
image[288:304] = b"ESPA:usb-8m".ljust(16, b"\0")
image[3] = 0x4f
assert not is_usb_app(image)
assert not is_usb_app(image[:12])
image[3], image[32] = 0x3f, 0
assert not is_usb_app(image)
image[32] = 0x32
image[288:304] = b"ESPA:stopwatch".ljust(16, b"\0")
assert not is_ota_app(image, "stopwatch")  # 8 MiB header: not the StopWatch's
image[3] = 0x4f
assert is_ota_app(image, "stopwatch") and not is_usb_app(image) and not is_ota_app(image, "usb-8m")
assert not is_ota_app(image, "note4-ble") and not is_ota_app(image, "unknown")
image[288:304] = b"ESPA:note4-ble".ljust(16, b"\0")
assert not is_ota_app(image, "stopwatch")
print("Build target isolation, flash safeguards and OTA image checks passed")

if "--built-images" in sys.argv:
    for directory, target in (("", b"ESPA:usb-8m"), ("ble-hid", b"ESPA:ble-8m"), ("note4", b"ESPA:note4-ble")):
        for suffix in ("bin", "bootloader.bin", "merged.bin"):
            path = hardware / "build" / directory / f"hid_bridge.ino.{suffix}"
            data = path.read_bytes()
            if suffix == "bin":
                assert data[288:304] == target.ljust(16, b"\0"), path
            assert is_usb_app(data) == (directory == "" and suffix == "bin"), path
    print("Target marker and USB OTA checks passed for all nine images across three targets")
    # The default image is the USB+BLE one (it takes `hidmode usb|ble`), on the USB board's channel; --usb-only is too
    assert b"hidmode [usb|ble]" in (hardware / "build/hid_bridge.ino.bin").read_bytes()
    usb_only = hardware / "build/usb-only/hid_bridge.ino.bin"
    if usb_only.exists():  # flash.sh --usb-only --build-only
        data = usb_only.read_bytes()
        assert is_usb_app(data) and b"hidmode [usb|ble]" not in data, usb_only
        print("The default image carries USB and BLE HID; both it and --usb-only take the USB OTA channel")
    stopwatch = hardware / "build/stopwatch/hid_bridge.ino.bin"
    if stopwatch.exists():  # flash.sh --stopwatch --build-only
        data = stopwatch.read_bytes()
        assert data[288:304] == b"ESPA:stopwatch".ljust(16, b"\0") and not is_usb_app(data), stopwatch
        assert is_ota_app(data, "stopwatch"), stopwatch
        print("StopWatch image carries its own marker: refused by the USB OTA channel, taken by its own")
