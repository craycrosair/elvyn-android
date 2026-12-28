#!/usr/bin/env bash
# Runs the SQLCipher tests and drives the optimised app from first start to factory reset on a connected emulator.
# Build first: ./gradlew :app:assembleRelease :core:database:assembleDebugAndroidTest -Pelvyn.abis=x86_64 -Pelvyn.selfTest=true
# Everything the test app holds is deleted. It installs beside the real app, never over it.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."

PKG=com.elvyn.app.selftest
APK=app/build/outputs/apk/release/app-release.apk
OUT="${1:-build/emulator-self-test}"
TAG=ElvynSelfTest
mkdir -p "$OUT"
result=0

echo "== SQLCipher tests"
adb install -r -t core/database/build/outputs/apk/androidTest/debug/database-debug-androidTest.apk > /dev/null
adb shell am instrument -w com.elvyn.core.database.test/androidx.test.runner.AndroidJUnitRunner | tee "$OUT/sqlcipher.txt"
grep -q "^OK (" "$OUT/sqlcipher.txt" || result=1

run_phase() { # name, seconds
    adb logcat -c
    # Without --activity-clear-task Android only shows the test of an earlier phase again while the app still runs.
    adb shell am start -W --activity-clear-task -n "$PKG/com.elvyn.app.selftest.SelfTestActivity" --es phase "$1" > /dev/null
    local waited=0
    until adb logcat -d -s "$TAG:*" | grep -q "DONE phase=$1"; do
        sleep 5; waited=$((waited + 5))
        if [ "$waited" -ge "$2" ] || ! adb shell pidof "$PKG" > /dev/null; then break; fi
    done
    adb logcat -d > "$OUT/logcat-$1.txt"
    adb logcat -d -v raw -s "$TAG:*" | grep -E "^(PASS|FAIL|DONE)" | tee "$OUT/$1.txt" || true
    if ! grep -q "DONE phase=$1 failures=0" "$OUT/$1.txt"; then
        echo "phase $1 did not pass after $waited s"
        grep -E "FATAL EXCEPTION|AndroidRuntime|libc    :|DEBUG   :" -A25 "$OUT/logcat-$1.txt" | head -120 || true
        echo "-- what the engine and the PDF library said"
        grep -E "ElvynLlama|PdfBox" "$OUT/logcat-$1.txt" | cut -c1-240 | tail -60 || true
        return 1
    fi
}

screen() { # name: writes the picture and what a screen reader would see
    adb exec-out screencap -p > "$OUT/$1.png"
    for _ in 1 2 3 4 5; do
        adb shell uiautomator dump /sdcard/ui.xml 2>&1 | grep -q "dumped to" && break
        sleep 1
    done
    adb exec-out cat /sdcard/ui.xml > "$OUT/$1.xml"
}

tap() { # name of a screen that was just written, text or description to tap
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

type_text() { # name for the screen, text without quotes. Word by word, because a slow emulator loses letters of a long text.
    local word try
    adb shell input keycombination KEYCODE_CTRL_LEFT KEYCODE_A; adb shell input keyevent KEYCODE_DEL # what an earlier try left
    for word in $2; do adb shell input text "${word}%s"; done
    for try in 1 2 3 4 5 6; do
        sleep 1; screen "$1"
        if grep -qF "$2" "$OUT/$1.xml"; then return 0; fi
    done
    echo "-- after $try looks the message field held: $(grep -oE 'text="[^"]*" [^>]*class="android.widget.EditText"' "$OUT/$1.xml" | head -1 | cut -c1-200)"
    return 1
}

expect() { # what is checked, screen, text that must be there
    if grep -qF "$3" "$OUT/$2.xml"; then echo "PASS $1"; else echo "FAIL $1: '$3' is not on the screen"; return 1; fi
}

ui_checks() {
    local failed=0
    screen chat
    tap chat "Memory" && screen memory && expect "the Memory screen opens" memory "Export encrypted" || failed=1
    adb shell input keyevent KEYCODE_BACK; sleep 2; screen back
    expect "Back returns to the chat" back "Message for Coco" || failed=1

    tap back "Message for Coco" || failed=1
    adb shell input text "Count%sfrom%s1%sto%s900,%sone%snumber%son%seach%sline."
    sleep 1; screen typed
    tap typed "Send message" || failed=1
    sleep 12
    adb exec-out screencap -p > "$OUT/reply-early.png"
    sleep 15
    adb exec-out screencap -p > "$OUT/reply-later.png"
    if cmp -s "$OUT/reply-early.png" "$OUT/reply-later.png"; then echo "FAIL a reply moves on screen while it is written"; failed=1
    else echo "PASS a reply moves on screen while it is written"; fi
    leaves_while_replying || failed=1
    offered_timer || failed=1
    shared_text || failed=1
    return $failed
}

# Nothing may be set before the tap, and the tap opens the phone's own clock (T-067).
offered_timer() {
    local front _
    screen before-timer
    tap before-timer "Message for Coco" || return 1
    type_text timer-typed "Set a timer for 10 minutes" || return 1
    tap timer-typed "Send message" || return 1
    for _ in 1 2 3 4 5 6; do # a slow emulator needs more than a moment
        sleep 3; screen offer
        if grep -qF "Timer for 10 minutes" "$OUT/offer.xml"; then break; fi
    done
    expect "a timer is offered in the chat" offer "Timer for 10 minutes" || return 1
    tap offer "Open in clock" || return 1
    sleep 3
    front=$(adb shell dumpsys activity activities | grep -m1 -E "topResumedActivity|mResumedActivity" || true)
    adb exec-out screencap -p > "$OUT/clock.png"
    adb shell am start -W -n "$PKG/com.elvyn.app.MainActivity" > /dev/null; sleep 2
    if grep -q "clock" <<< "$front"; then echo "PASS a tap opens the phone's clock"; else echo "FAIL a tap opens the phone's clock: $front"; return 1; fi
}

shared_text() {
    adb shell am start -W -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT "'a passage from another app'" -n "$PKG/com.elvyn.app.MainActivity" > /dev/null
    sleep 3; screen shared
    expect "text shared by another app waits in the message field" shared "a passage from another app"
}

service_runs() { adb shell dumpsys activity services "$PKG" | grep -A25 "ReplyService" | grep "isForeground=true" > /dev/null; }
notified() { adb shell dumpsys notification --noredact | grep -F "pkg=$PKG" -A40 | grep -F "$1" > /dev/null; }

# Android 14 stops an app about ten seconds after it left the screen. The reply must end all the same (T-059).
# The small model may answer in a few words, and then there is nothing to go on. In a new chat it writes stories of
# hundreds of words; after a short reply it keeps to short ones. So each attempt starts a new chat.
leaves_while_replying() {
    local waited=0 failed=1 attempt questions=(
        "" "Write a long story about a lighthouse keeper. Use many paragraphs."
        "Tell me a long tale about a keeper of a lighthouse. Use many paragraphs."
        "Explain in ten paragraphs how a lighthouse and its keeper work."
        "Write a long story about a ship that looks for a lighthouse. Use many paragraphs."
    )
    for attempt in 1 2 3 4; do
        adb shell input keyevent KEYCODE_WAKEUP; adb shell wm dismiss-keyguard; sleep 1
        adb shell am start -W -n "$PKG/com.elvyn.app.MainActivity" > /dev/null; sleep 2
        screen "ask-$attempt"
        if grep -qF "Stop generation" "$OUT/ask-$attempt.xml"; then tap "ask-$attempt" "Stop generation" || true; screen "ask-$attempt"; fi
        tap "ask-$attempt" "New conversation" || return 1
        screen "ask-$attempt"
        tap "ask-$attempt" "Message for Coco" || return 1
        type_text "asked-$attempt" "${questions[$attempt]}" || continue
        tap "asked-$attempt" "Send message" || return 1
        sleep 2
        adb logcat -c
        adb shell input keyevent KEYCODE_HOME; sleep 3
        if ! { service_runs && notified "Coco is writing your reply"; }; then
            echo "-- attempt $attempt: nothing was running 5 s after the question"
            adb shell dumpsys activity services "$PKG" | grep -E "ServiceRecord|isForeground" | head -10 || true
            adb logcat -d | grep -E "ReplyService|ForegroundService|ElvynLlama" | tail -12 | cut -c1-240 || true
            continue
        fi
        adb shell input keyevent KEYCODE_SLEEP
        waited=0
        until notified "Your reply is ready" || notified "A reply stopped early"; do
            sleep 5; waited=$((waited + 5))
            if [ "$waited" -ge 400 ]; then echo "FAIL the reply did not end in the background ($waited s)"; break 2; fi
        done
        if [ "$waited" -ge 15 ]; then failed=0; break; fi
        echo "-- attempt $attempt: the reply was too short to tell ($waited s)"
    done
    if [ "$failed" = 0 ]; then echo "PASS a reply goes on after the app was left, and a notification says that it ended after $waited s with the screen off"
    else echo "FAIL a reply goes on after the app was left"; fi
    if service_runs; then echo "FAIL nothing keeps running after the reply"; failed=1; else echo "PASS nothing keeps running after the reply"; fi
    adb shell dumpsys activity services "$PKG" > "$OUT/services.txt"
    adb shell dumpsys notification --noredact | grep -F "pkg=$PKG" -A40 > "$OUT/notifications.txt" || true
    adb shell input keyevent KEYCODE_WAKEUP; adb shell wm dismiss-keyguard; sleep 1
    adb shell am start -W -n "$PKG/com.elvyn.app.MainActivity" > /dev/null; sleep 3
    screen returned
    if notified "Your reply is ready"; then echo "FAIL opening the app clears the notification"; failed=1
    else echo "PASS opening the app clears the notification"; fi
    expect "the chat is there again" returned "Message for Coco" || failed=1
    return $failed
}

raw() { adb exec-out screencap > "$OUT/$1.raw"; } # pixels without packing, to compare
same_pixels() { # two raw pictures: is the middle of the screen the same? The top holds the clock, the bottom a cursor.
    python3 - "$OUT/$1.raw" "$OUT/$2.raw" <<'PY'
import struct, sys
a, b = (open(p, "rb").read() for p in sys.argv[1:])
width, height = struct.unpack("<II", a[:8])
start = len(a) - width * height * 4
part = slice(start + width * 4 * (height * 6 // 100), start + width * 4 * (height * 70 // 100))
sys.exit(0 if len(a) == len(b) and a[part] == b[part] else 1)
PY
}

hold() { adb emu sensor set acceleration "$1" > /dev/null; } # x:y:z of the pull of the earth, as if a hand turned the phone

hair_at() { # a raw picture, the screen it was taken of, what Coco is called there: how far right the white hair is, in pixels
    python3 - "$OUT/$1.raw" "$OUT/$2.xml" "$3" <<'PY'
import re, struct, sys, xml.etree.ElementTree as ET
data = open(sys.argv[1], "rb").read()
width, height = struct.unpack("<II", data[:8])
start = len(data) - width * height * 4
node = next(n for n in ET.parse(sys.argv[2]).iter("node") if n.get("content-desc") == sys.argv[3])
x1, y1, x2, y2 = map(int, re.findall(r"-?\d+", node.get("bounds")))
total = count = 0
for y in range(y1, y1 + (y2 - y1) * 22 // 100):
    for x in range(x1, x2):
        at = start + 4 * (y * width + x)
        r, g, b = data[at:at + 3]
        if min(r, g, b) > 170:
            total += x; count += 1
print(round(total / count, 2) if count > 500 else "none")
PY
}

reads_motion() { # Android lists who listens by the name of a class, which R8 shortens, and by the number of the app
    local app
    app=$(adb shell pm list packages -U "$PKG" | tr -d '\r' | sed -n "s/^package:$PKG uid:\([0-9]*\).*/\1/p")
    adb shell dumpsys sensorservice | tr -d '\r' | sed '/Previous Registrations/,$d' > "$OUT/sensors.txt"
    if [ -z "$app" ] || ! grep -q "active connections" "$OUT/sensors.txt"; then echo "FAIL the list of who reads the sensors can be read"; tail -5 "$OUT/sensors.txt"; return 2; fi
    grep -E "uid $app( |$)" "$OUT/sensors.txt" > /dev/null
}

left_alone() { # when. Not being able to tell is a failure too.
    local answer=0
    reads_motion || answer=$?
    if [ "$answer" = 1 ]; then echo "PASS the motion sensor is left alone $1"; else echo "FAIL the motion sensor is left alone $1"; return 1; fi
}

frames() { # what was drawn since the last call. The emulator draws without a graphics chip, so a phone is much faster.
    adb shell dumpsys gfxinfo "$PKG" | grep -E "Total frames|Janky frames:|50th percentile|90th percentile|99th percentile" | head -5 | tr -s ' \r\n' ' '
    echo
    adb shell dumpsys gfxinfo "$PKG" reset > /dev/null
}

rock() { # seconds: turns the phone from side to side, then nods it
    python3 - "$1" <<'PY'
import math, subprocess, sys, time
start = time.time(); length = float(sys.argv[1])
while (t := (time.time() - start) / length) < 1:
    side, nod = (math.sin(t * 4 * math.pi), 0) if t < 0.6 else (0, math.sin((t - 0.6) * 5 * math.pi))
    a, b = 0.36 * side, math.radians(45) + 0.32 * nod
    pull = 9.81 * math.sin(a), 9.81 * math.cos(a) * math.sin(b), 9.81 * math.cos(a) * math.cos(b)
    subprocess.run(["adb", "emu", "sensor", "set", "acceleration", ":".join(f"{v:.3f}" for v in pull)], stdout=subprocess.DEVNULL)
    time.sleep(0.03)
PY
    hold 0:6.94:6.94
}

# Coco turns with the phone and with a finger, and reads the motion sensor only while the app is in front (T-074).
tilt() {
    local failed=0 left right middle x1 y1 x2 y2
    hold 0:6.94:6.94; sleep 12 # the middle settles
    screen coco-tilt
    if reads_motion; then echo "PASS Coco reads the motion sensor while the app is in front"; else echo "FAIL Coco reads the motion sensor while the app is in front"; grep -A30 "active connections" "$OUT/sensors.txt" | head -40; failed=1; fi
    raw middle; hold 3.4:6.5:6.5; sleep 1; raw left; hold -3.4:6.5:6.5; sleep 1; raw right; hold 0:6.94:6.94
    left=$(hair_at left coco-tilt "Coco waves hello"); middle=$(hair_at middle coco-tilt "Coco waves hello"); right=$(hair_at right coco-tilt "Coco waves hello")
    if python3 -c "import sys; l, m, r = map(float, sys.argv[1:]); sys.exit(not (l < m - 1 and r > m + 1))" "$left" "$middle" "$right"; then
        echo "PASS the hair follows the tilt (left $left, middle $middle, right $right)"
    else echo "FAIL the hair follows the tilt (left $left, middle $middle, right $right)"; failed=1; fi

    read -r x1 y1 x2 y2 < <(python3 - "$OUT/coco-tilt.xml" <<'PY'
import re, sys, xml.etree.ElementTree as ET
node = next(n for n in ET.parse(sys.argv[1]).iter("node") if n.get("content-desc") == "Coco waves hello")
print(*re.findall(r"-?\d+", node.get("bounds")))
PY
    )
    sleep 12
    adb shell input motionevent DOWN $((x1 + 12)) $(((y1 + y2) / 2)); sleep 1; raw left
    adb shell input motionevent MOVE $((x2 - 12)) $(((y1 + y2) / 2)); sleep 1; raw right
    adb shell input motionevent UP $((x2 - 12)) $(((y1 + y2) / 2))
    left=$(hair_at left coco-tilt "Coco waves hello"); right=$(hair_at right coco-tilt "Coco waves hello")
    if python3 -c "import sys; l, r = map(float, sys.argv[1:]); sys.exit(not l < r - 2)" "$left" "$right"; then echo "PASS the hair follows a finger (left $left, right $right)"
    else echo "FAIL the hair follows a finger (left $left, right $right)"; failed=1; fi

    frames > /dev/null; sleep 6; echo "-- frames at rest: $(frames)" | tee "$OUT/coco-frames.txt"
    adb shell screenrecord --time-limit 14 --bit-rate 16000000 /sdcard/coco-welcome.mp4 & sleep 1; rock 11; wait $! || true
    adb pull /sdcard/coco-welcome.mp4 "$OUT/coco-welcome.mp4" > /dev/null || true
    frames > /dev/null; rock 6; echo "-- frames while the phone turns: $(frames)" | tee -a "$OUT/coco-frames.txt"

    adb shell input keyevent KEYCODE_HOME; sleep 3
    left_alone "when the app is not in front" || failed=1
    return $failed
}

# Every pose and a few faces, large, at both ends of the tilt.
tilt_pictures() {
    adb shell am start -W --activity-clear-task -n "$PKG/com.elvyn.app.selftest.CocoActivity" --ez large true > /dev/null; sleep 12
    adb exec-out screencap -p > "$OUT/coco-tilt-middle.png"
    hold 3.4:6.5:6.5; sleep 1; adb exec-out screencap -p > "$OUT/coco-tilt-left.png"
    hold 0:6.94:6.94; sleep 12
    hold -3.4:6.5:6.5; sleep 1; adb exec-out screencap -p > "$OUT/coco-tilt-right.png"
    hold 0:6.94:6.94; sleep 12
    hold 0:3.8:9.0; sleep 1; adb exec-out screencap -p > "$OUT/coco-tilt-up.png"
    hold 0:6.94:6.94; sleep 12
    hold 0:9.0:3.8; sleep 1; adb exec-out screencap -p > "$OUT/coco-tilt-down.png"
    hold 0:6.94:6.94; sleep 8
    adb shell screenrecord --time-limit 14 --bit-rate 20000000 /sdcard/coco-large.mp4 & sleep 1; rock 11; wait $! || true
    adb pull /sdcard/coco-large.mp4 "$OUT/coco-large.mp4" > /dev/null || true
}

# The welcome, an empty chat without a model and the documents, before anything is in the app. Then all faces and poses.
coco() {
    local failed=0 try
    adb shell am start -W -n "$PKG/com.elvyn.app.MainActivity" > /dev/null; sleep 8
    screen coco-welcome
    expect "Coco waves on the first screen" coco-welcome "Coco waves hello" || failed=1
    raw one; sleep 1; raw two
    if same_pixels one two; then echo "FAIL Coco moves"; failed=1; else echo "PASS Coco moves"; fi
    tilt || failed=1

    adb shell settings put global animator_duration_scale 0
    adb shell am force-stop "$PKG"; adb shell am start -W -n "$PKG/com.elvyn.app.MainActivity" > /dev/null; sleep 6
    raw one; sleep 3; raw two; sleep 4; raw three
    if same_pixels one two && same_pixels one three; then echo "PASS Coco stands still when animations are off in Android"
    else echo "FAIL Coco stands still when animations are off in Android"; failed=1; fi
    left_alone "when animations are off" || failed=1
    adb shell settings put global animator_duration_scale 1

    for try in 1 2 3 4 5 6; do
        screen coco-scrolled
        if grep -qF "Look around first" "$OUT/coco-scrolled.xml"; then break; fi
        adb shell input swipe 540 1700 540 700 300; sleep 1
    done
    tap coco-scrolled "Look around first" || return 1
    sleep 2; screen coco-asleep
    expect "Coco sleeps in a chat without a model" coco-asleep "Coco is asleep" || failed=1
    tap coco-asleep "Library" && screen coco-library && tap coco-library "Documents (0)" && screen coco-documents || return 1
    expect "Coco sits with a book at the documents" coco-documents "Coco with an open book" || failed=1

    adb shell am start -W -n "$PKG/com.elvyn.app.selftest.CocoActivity" > /dev/null; sleep 3
    adb exec-out screencap -p > "$OUT/coco-all.png"
    adb shell am start -W --activity-clear-task -n "$PKG/com.elvyn.app.selftest.CocoActivity" --ez light true > /dev/null; sleep 3
    adb exec-out screencap -p > "$OUT/coco-all-light.png"
    tilt_pictures
    if adb shell pidof "$PKG" > /dev/null; then echo "PASS all faces and poses are drawn"; else echo "FAIL all faces and poses are drawn"; failed=1; fi
    adb shell input keyevent KEYCODE_HOME; sleep 2; adb shell input swipe 540 1900 540 500 300; sleep 3
    adb exec-out screencap -p > "$OUT/coco-icon.png"
    rm -f "$OUT"/*.raw
    return $failed
}

echo "== App, first start"
adb uninstall "$PKG" > /dev/null 2>&1 || true
adb install "$APK" > /dev/null
adb shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS
echo "== Coco"
coco || result=1
adb shell pm clear "$PKG" > /dev/null # the test starts like a new app
adb shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS
run_phase first 2400 || result=1

adb shell am start -W -n "$PKG/com.elvyn.app.MainActivity" > /dev/null
sleep 6
adb exec-out screencap -p > "$OUT/chat.png"

echo "== Screens"
ui_checks || result=1

echo "== Other languages"
language() { # code, the message field, Library, a title in Library: all as this language writes them
    local failed=0
    adb shell cmd locale set-app-locales "$PKG" --locales "$1"
    adb shell am start -W -n "$PKG/com.elvyn.app.MainActivity" > /dev/null; sleep 4
    screen "chat-$1"
    expect "the chat is written in the chosen language ($1)" "chat-$1" "$2" || failed=1
    tap "chat-$1" "$3" && screen "library-$1" && expect "so is Library ($1)" "library-$1" "$4" || failed=1
    adb shell input keyevent KEYCODE_BACK; sleep 1
    return $failed
}
language ml "Coco-യ്ക്കുള്ള സന്ദേശം" "ലൈബ്രറി" "മോഡുകൾ" || result=1
language hi "Coco के लिए संदेश" "लाइब्रेरी" "मोड" || result=1
adb shell cmd locale set-app-locales "$PKG" # back to the language of the phone

echo "== A question for the night"
night() {
    local waited=0
    run_phase evening 90 || return 1
    # The question alone must start nothing while the app is in use or the phone is not idle.
    if adb shell dumpsys jobscheduler | grep -F "$PKG/com.elvyn.app.NightJobService" > /dev/null; then echo "PASS the work is waiting for the charger"
    else echo "FAIL no work is scheduled for the night"; return 1; fi
    adb shell input keyevent KEYCODE_HOME; sleep 3
    adb logcat -c
    adb shell cmd jobscheduler run -f "$PKG" 4 # as if the phone were charging and idle
    until notified "The answer to your question is ready" || notified "A question for the night got no answer"; do
        sleep 5; waited=$((waited + 5))
        if [ "$waited" -ge 400 ]; then break; fi
    done
    if notified "The answer to your question is ready"; then echo "PASS the question was answered after $waited s while nobody used the app"
    else echo "FAIL the question was not answered in $waited s"; adb logcat -d | grep -E "ElvynLlama|NightJob|JobScheduler|AndroidRuntime" | tail -30 | cut -c1-220 || true; return 1; fi
    run_phase morning 60
}
night || result=1

echo "== App, after Android closed it"
# Android closes only apps that nobody looks at. When the app leaves the screen, it keeps what the model has read.
adb shell input keyevent KEYCODE_HOME
sleep 10
adb shell am force-stop "$PKG"
adb shell cmd thermalservice override-status 1 > /dev/null # the app must notice
run_phase second 900 || result=1
adb shell cmd thermalservice reset > /dev/null

adb shell am start -W -n "$PKG/com.elvyn.app.MainActivity" > /dev/null
sleep 6
adb exec-out screencap -p > "$OUT/fresh-start.png"
adb shell pidof "$PKG" > /dev/null || { echo "The app is not running at the end"; result=1; }
exit $result
