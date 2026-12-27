#!/usr/bin/env bash
# Installs the phone APK on an emulator that translates ARM code and goes through first start and a restart.
# It shows that this exact file installs and opens, not how fast it is. Usage: scripts/start_test_version.sh <apk> [out dir]
set -euo pipefail
APK="$1"; OUT="${2:-build/test-version}"; PKG=com.elvyn.app.test
mkdir -p "$OUT"
echo "processor types: $(adb shell getprop ro.product.cpu.abilist | tr -d '\r')"

screen() { # name, text to wait for
    for _ in $(seq 40); do
        adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1 || true
        adb exec-out cat /sdcard/ui.xml > "$OUT/$1.xml" 2> /dev/null || true
        if grep -qF "$2" "$OUT/$1.xml"; then echo "PASS $1"; adb exec-out screencap -p > "$OUT/$1.png"; return 0; fi
        sleep 3
    done
    echo "FAIL $1: '$2' is not on the screen"
    grep -oE 'text="[^"]+"' "$OUT/$1.xml" | head -30 || true
    adb logcat -d | grep -E "FATAL|AndroidRuntime|libc    |DEBUG   |Elvyn|linker" | tail -60 || true
    return 1
}

tap() { # screen, text
    # shellcheck disable=SC2046
    adb shell input tap $(python3 - "$OUT/$1.xml" "$2" <<'PY'
import re, sys, xml.etree.ElementTree as ET
for node in ET.parse(sys.argv[1]).iter("node"):
    if sys.argv[2] in (node.get("text"), node.get("content-desc")):
        x1, y1, x2, y2 = map(int, re.findall(r"-?\d+", node.get("bounds")))
        print((x1 + x2) // 2, (y1 + y2) // 2)
        break
else:
    sys.exit(f"'{sys.argv[2]}' is not on the screen")
PY
    )
}

adb install "$APK"
adb shell dumpsys package "$PKG" | grep -E "versionName|primaryCpuAbi"
adb logcat -c
adb shell am start -W -n "$PKG/com.elvyn.app.MainActivity"
screen first-start "Meet Elvyn"
for _ in 1 2 3 4; do
    grep -qF "Skip for now and explore offline" "$OUT/first-start.xml" && break
    adb shell input swipe 500 1500 500 500 300; sleep 2; screen first-start "Elvyn" > /dev/null || true
done
tap first-start "Skip for now and explore offline"
screen chat "Message for Elvyn"
adb shell am force-stop "$PKG"
adb shell am start -W -n "$PKG/com.elvyn.app.MainActivity"
screen chat-after-restart "Message for Elvyn"
adb logcat -d | grep -E "ElvynLlama|UnsatisfiedLink" | cut -c1-240 | tail -20 || true
if adb logcat -d | grep -qE "FATAL EXCEPTION|UnsatisfiedLinkError"; then echo "FAIL an error in the log"; exit 1; fi
echo "PASS the phone APK installs, opens and keeps its data after a restart"
