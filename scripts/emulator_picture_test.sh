#!/usr/bin/env bash
# Downloads the picture maker (655 MB) in the app on a connected emulator and makes pictures with it: without a chat model
# and beside one, stopped, with the app left and the screen off, and with the app killed in the middle.
# Build first: ./gradlew :app:assembleRelease -Pelvyn.abis=x86_64 -Pelvyn.selfTest=true
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."

PKG=com.elvyn.app.selftest
APK="${APK:-app/build/outputs/apk/release/app-release.apk}"
OUT="${1:-build/emulator-picture-test}"
TAG=ElvynSelfTest
mkdir -p "$OUT"
result=0
pass() { echo "PASS $1"; }
fail() { echo "FAIL $1"; result=1; }

phase() { # name, seconds
    adb logcat -c
    adb shell am start -W --activity-clear-task -n "$PKG/com.elvyn.app.selftest.SelfTestActivity" --es phase "$1" > /dev/null
    for _ in $(seq $(($2 / 3))); do
        if adb logcat -d -s "$TAG:*" | grep -q "DONE phase=$1" || ! adb shell pidof "$PKG" > /dev/null; then break; fi
        sleep 3
    done
    adb logcat -d > "$OUT/logcat-$1.txt"
    adb logcat -d -v raw -s "$TAG:*" | grep -E "^(PASS|FAIL|DONE)" | tee "$OUT/$1.txt" || true
    grep -E "ElvynLlama.*Picture: " "$OUT/logcat-$1.txt" | sed 's/^.*Picture: /-- engine: /' || true
    if ! grep -q "DONE phase=$1 failures=0" "$OUT/$1.txt"; then
        fail "phase $1"
        grep -E "FATAL EXCEPTION|AndroidRuntime|libc    :|DEBUG   :" -A25 "$OUT/logcat-$1.txt" | head -80 || true
        grep -E "ElvynLlama|lowmemorykiller" "$OUT/logcat-$1.txt" | cut -c1-240 | tail -40 || true
    fi
}

screen() { # name: writes the picture and what a screen reader would see
    adb exec-out screencap -p > "$OUT/$1.png"
    adb shell rm -f /sdcard/ui.xml
    for _ in 1 2 3 4 5; do adb shell uiautomator dump /sdcard/ui.xml 2>&1 | grep -q "dumped to" && break; sleep 1; done
    adb exec-out cat /sdcard/ui.xml > "$OUT/$1.xml"
}

tap() { # screen that was just written, text or description to tap
    local at
    at=$(python3 - "$OUT/$1.xml" "$2" <<'PY'
import re, sys, xml.etree.ElementTree as ET
for node in ET.parse(sys.argv[1]).iter("node"):
    if sys.argv[2] in (node.get("text"), node.get("content-desc")):
        x1, y1, x2, y2 = map(int, re.findall(r"-?\d+", node.get("bounds")))
        print((x1 + x2) // 2, (y1 + y2) // 2)
        break
else:
    sys.exit(f"'{sys.argv[2]}' is not on the screen")
PY
    ) || return 1
    # shellcheck disable=SC2086
    adb shell input tap $at
    sleep 2
}

shows() { # what is checked, screen, text
    if grep -qF "$3" "$OUT/$2.xml"; then pass "$1"; else fail "$1: '$3' is not on the screen"; fi
}

ask() { # name for the screens, text without quotes: asks for a picture by the menu, as someone who does not know the words would
    local word
    adb shell am start -W -n "$PKG/com.elvyn.app.MainActivity" > /dev/null; sleep 4
    screen "$1"
    tap "$1" "Attach a photo or document" && screen "$1-menu" && tap "$1-menu" "Make a picture" && screen "$1-mode" || return 1
    # The question inside the empty field lies under the field itself, where a screen reader does not see it.
    shows "the screen says that the next message is for a picture" "$1-mode" "Write a message instead"
    tap "$1-mode" "Message for Coco" || return 1
    for word in $2; do adb shell input text "${word}%s"; done
    sleep 2; screen "$1-typed"
    tap "$1-typed" "Send message"
}

service_runs() { adb shell dumpsys activity services "$PKG" | grep -A25 "ReplyService" | grep "isForeground=true" > /dev/null; }
notified() { adb shell dumpsys notification --noredact | grep -F "pkg=$PKG" -A40 | grep -F "$1" > /dev/null; }

adb uninstall "$PKG" > /dev/null 2>&1 || true
adb install "$APK" > /dev/null
adb shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS
adb logcat -G 8M || true
phase pictures 2700

echo "== On the screen"
if ask leave "two green parrots on a branch"; then
    screen making
    shows "the chat goes to the picture that is being made" making "Making your picture…"
    echo "== Left, with the screen off"
    adb shell input keyevent KEYCODE_HOME; sleep 3
    if service_runs && notified "Coco is making your picture"; then pass "the picture goes on after the app was left"; else fail "the picture does not go on after the app was left"; fi
    adb shell input keyevent KEYCODE_SLEEP
    waited=0
    until notified "Your reply is ready" || notified "A reply stopped early" || [ "$waited" -ge 600 ]; do sleep 5; waited=$((waited + 5)); done
    if notified "Your reply is ready"; then pass "a notification says that it is ready, after $waited s"; else fail "no picture after $waited s"; fi
    adb shell input keyevent KEYCODE_WAKEUP; adb shell wm dismiss-keyguard; sleep 1
    adb shell am start -W -n "$PKG/com.elvyn.app.MainActivity" > /dev/null; sleep 4
    screen made
    shows "the picture is in the chat" made "Picture that Coco made"
    shows "it can be saved" made "Save to photos"
    if tap made "Share"; then
        sleep 3
        front=$(adb shell dumpsys activity activities | grep -m1 -E "topResumedActivity|mResumedActivity" || true)
        adb exec-out screencap -p > "$OUT/share.png"
        if grep -qiE "chooser|resolver" <<< "$front"; then pass "Share opens Android's share sheet"; else fail "Share opened: $front"; fi
        adb shell input keyevent KEYCODE_BACK; sleep 2
    else fail "no Share button"; fi
else fail "a picture cannot be asked for by the menu"; fi

echo "== Killed in the middle"
if ask lost "an old lighthouse in a storm"; then
    sleep 5
    adb shell am force-stop "$PKG"
    phase picture-lost 900
else fail "a second picture cannot be asked for"; fi
grep -hE "FATAL EXCEPTION|Fatal signal" -A12 "$OUT"/logcat-*.txt | head -60 | grep . && fail "the app crashed" || pass "no crash"
exit $result
