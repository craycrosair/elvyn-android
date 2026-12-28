#!/usr/bin/env bash
# Starts a 2 GB download in the app on a connected emulator, then does what people do: open another app, lock the phone,
# lose the connection, swipe the app away. It also kills the process. The download must still arrive complete.
# Build first: ./gradlew :app:assembleRelease -Pelvyn.abis=x86_64 -Pelvyn.selfTest=true
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."

PKG=com.elvyn.app.selftest
APK="${APK:-app/build/outputs/apk/release/app-release.apk}"
OUT="${1:-build/emulator-download-test}"
TAG=ElvynSelfTest
TOTAL=2011 # MB
mkdir -p "$OUT"
result=0
sdk=$(adb shell getprop ro.build.version.sdk | tr -d '\r')
pass() { echo "PASS $1"; }
fail() { echo "FAIL $1"; result=1; }

phase() { # name, seconds
    # The flags (new task, clear task) make a new activity where one is already open. The process stays.
    adb shell am start -W -f 0x10008000 -n "$PKG/com.elvyn.app.selftest.SelfTestActivity" --es phase "$1" > /dev/null
    for _ in $(seq "$2"); do
        if adb logcat -d -s "$TAG:*" | grep -q "DONE phase=$1"; then break; fi
        sleep 1
    done
    adb logcat -d -v raw -s "$TAG:*" | grep -E "^(PASS|FAIL|DONE)" | tail -2 || true
    adb logcat -d -s "$TAG:*" | grep -q "DONE phase=$1 failures=0" || fail "phase $1"
    adb logcat -d >> "$OUT/logcat.txt"
    adb logcat -c
}

notes() { adb shell dumpsys notification --noredact | grep -A60 "NotificationRecord.*pkg=$PKG " || true; }
# The progress people see. Empty when no notification shows any.
seen() { notes | grep -oE "android.text=String \([0-9]+ of [0-9]+ MB" | grep -oE "[0-9]+" | head -1 || true; }
finished() { notes | grep -q "is on this phone now, and the file is the original"; }
checking() { notes | grep -q "Checking the file"; }
adj() { adb shell 'cat /proc/$(pidof '"$PKG"')/oom_score_adj' 2>/dev/null | tr -d '\r' || true; }

kill_app() { # pidof and kill in one step, because the pid can change
    adb shell 'kill -9 $(pidof '"$PKG"')' || fail "the app was not running"
    sleep 1
}

part_size() { adb shell "find /data/data/$PKG/files -name '*.part' -exec stat -c %s {} +" | tr -d '\r' | paste -sd+ - || true; }
has_job() { adb shell dumpsys jobscheduler "$PKG" | grep -E "JOB #[^ ]+/[12]: .*$PKG" > /dev/null; }

moves() { # what happened, seconds, least MB that must be there already
    local start="" now="" least="${3:-0}" from=$SECONDS
    for _ in $(seq "$2"); do
        now=$(seen)
        if finished || checking; then fail "$1: the download was over before this could be tested"; return; fi
        if [ -n "$now" ] && [ -z "$start" ]; then
            start=$now
            [ "$start" -ge "$least" ] || { fail "$1: it started over, at $start MB after $least"; return; }
        fi
        if [ -n "$start" ] && [ "${now:-0}" -gt $((start + 3)) ]; then pass "$1: $start, then $now of $TOTAL MB (seen after $((SECONDS - from)) s)"; return; fi
        sleep 1
    done
    fail "$1: no progress in $2 s (${start:-nothing} to ${now:-nothing} MB)"
    explain
}

explain() { # what Android knows about the app
    echo "-- process: $(adb shell pidof "$PKG" || echo none)"
    echo "-- why earlier processes ended"
    adb shell dumpsys activity exit-info "$PKG" 2>/dev/null | grep -E "timestamp=|reason=|description=" | cut -c1-240 | head -20 || true
    echo "-- notifications and services"
    notes | grep -E "android.(title|text)=" || true
    adb shell dumpsys activity services "$PKG" | grep -E "ServiceRecord|isForeground" || true
    echo "-- jobs"
    adb shell dumpsys jobscheduler "$PKG" 2>/dev/null | sed -n '/^Registered\|^ *Registered\|^Job history\|JOB #/,$p' | grep -E "JOB #|$PKG|constraints|Ready|Backoff|failures|Run time|Enqueue|STOP|START|Pending|Active" | cut -c1-220 | head -60 || true
    echo "-- log"
    adb logcat -b main -b system -b crash -d | grep -E "$PKG|AndroidRuntime: [^>US]|ElvynSelfTest|lowmemorykiller" | grep -v WindowManager | cut -c1-260 | tail -50 || true
}

picture() { adb exec-out screencap -p > "$OUT/$1.png"; }
look() { # name: what a screen reader would see
    adb shell rm -f /sdcard/ui.xml
    for _ in 1 2 3 4 5; do adb shell uiautomator dump /sdcard/ui.xml 2>&1 | grep -q "dumped to" && break; sleep 1; done
    adb exec-out cat /sdcard/ui.xml > "$OUT/$1.xml"
}
tap() { # screen that was just written, text to tap in any case, text that the right one of several is closest to
    local at
    at=$(python3 - "$OUT/$1.xml" "$2" "${3:-}" <<'PY'
import re, sys, xml.etree.ElementTree as ET
screen, wanted, near = sys.argv[1:]
nodes = []
for node in ET.parse(screen).iter("node"):
    x1, y1, x2, y2 = map(int, re.findall(r"-?\d+", node.get("bounds")))
    nodes.append(((node.get("text", "").lower(), node.get("content-desc", "").lower()), (x1 + x2) // 2, (y1 + y2) // 2))
found = [(x, y) for words, x, y in nodes if wanted.lower() in words]
marks = [y for words, x, y in nodes if near and near.lower() in words[0]]
if not found or (near and not marks):
    sys.exit(f"'{wanted}' is not on the screen")
print(*min(found, key=lambda at: abs(at[1] - marks[0]) if marks else 0))
PY
    ) || return 1
    # shellcheck disable=SC2086
    adb shell input tap $at
    sleep 2
}
# About 60 Mbit/s for what this computer receives over HTTPS, so that the download lasts longer than the checks. The
# emulator's own setting has no effect on its Wi-Fi. Every check fails when the download is over before it.
slow() {
    [ -n "${CI:-}" ] || return 0
    local rule=(INPUT -p tcp --sport 443 -m hashlimit --hashlimit-name slow --hashlimit-above 7mb/s --hashlimit-burst 8mb -j DROP)
    while sudo iptables -D "${rule[@]}" 2>/dev/null; do :; done
    if [ "$1" = on ]; then sudo iptables -I "${rule[@]}"; fi
}
online() { adb shell svc wifi "$1"; adb shell svc data "$1"; }

echo "== Android API $sdk"
for _ in $(seq 20); do # Newer images are not ready for this right after they started.
    adb root > /dev/null 2>&1 || true
    if [ "$(timeout 10 adb shell id -u 2>/dev/null | tr -d '\r')" = 0 ]; then break; fi
    sleep 3
done
adb shell id -u > /dev/null
adb logcat -G 8M || true
adb uninstall "$PKG" > /dev/null 2>&1 || true
adb install "$APK" > /dev/null
slow on
adb logcat -c
phase download 180

echo "== The question about notifications"
adb shell am start -W -n "$PKG/com.elvyn.app.MainActivity" > /dev/null; sleep 5
picture question
if [ "$sdk" -ge 33 ]; then
    look question
    if tap question "Allow"; then pass "Android asks once whether the download may be shown"; else fail "no question about notifications"; fi
fi
picture app

echo "== Another app"
adb shell input keyevent KEYCODE_HOME; sleep 15
moves "in another app" 20
now=$(adj)
if [ -n "$now" ] && [ "$now" -lt 700 ]; then pass "Android counts the app as working ($now)"; else fail "Android may freeze the app (${now:-no process})"; fi

echo "== Locked, and asleep"
adb shell input keyevent KEYCODE_SLEEP
adb shell dumpsys battery unplug > /dev/null
adb shell dumpsys deviceidle enable > /dev/null || true
adb shell dumpsys deviceidle force-idle || true
sleep 10
moves "while the phone sleeps" 30
adb shell dumpsys deviceidle unforce > /dev/null || true
adb shell dumpsys battery reset > /dev/null
adb shell input keyevent KEYCODE_WAKEUP; adb shell wm dismiss-keyguard

echo "== No connection"
online disable; sleep 10
early=$(seen); sleep 10; before=$(seen)
notes > "$OUT/notifications-offline.txt"
if [ "$early" = "$before" ]; then pass "without a connection nothing arrives (${before:-no notification})"; else fail "the connection was not cut ($early to $before MB)"; fi
online enable
moves "after 20 s without a connection" 120 "${before:-1}"

echo "== Swiped away"
before=$(seen)
task=$(adb shell am stack list | tr -d '\r' | grep -B6 "$PKG/" | grep -oE "^ *(Stack|RootTask) id=[0-9]+" | tail -1 | grep -oE "[0-9]+$" || true)
if [ -n "$task" ]; then adb shell am stack remove "$task"; else fail "the app's task was not found"; adb shell am stack list; fi
sleep 5
if adb shell am stack list | grep -q "$PKG/"; then fail "the task is still there"; fi
moves "after swiping the app away" 120 "${before:-1}"

echo "== Killed while the screen is off"
# Android 14 and later do not start the job of a killed process again by themselves, and with the screen off they put
# their own timers back by minutes. With the screen on, luck can hide that.
adb shell dumpsys battery unplug > /dev/null
for n in $(seq "${KILLS:-3}"); do
    adb shell input keyevent KEYCODE_SLEEP; sleep 5
    before=$(seen)
    kill_app
    moves "after kill $n" 150 "${before:-1}"
done
adb shell dumpsys battery reset > /dev/null
adb shell input keyevent KEYCODE_WAKEUP; adb shell wm dismiss-keyguard
adb shell dumpsys jobscheduler "$PKG" 2>/dev/null | grep -E "(START|STOP).*$PKG" | tail -12 || true

if [ "$sdk" -ge 34 ]; then
    echo "== Killed, and Android forgot the download"
    before=$(seen)
    # First the jobs: Android can start a killed app again within milliseconds, and would then run what is cancelled later.
    adb shell cmd jobscheduler cancel "$PKG" 1 || true; adb shell cmd jobscheduler cancel "$PKG" 2 || true
    kill_app
    # The last alarm comes within 105 seconds. It may start a process, but no job, and it is not set again.
    sleep 110
    size=$(part_size); sleep 10
    if [ "$(part_size)" = "$size" ] && [ -n "$size" ] && [ -z "$(seen)" ] && ! has_job; then pass "nothing continues it ($size bytes)"
    else fail "something still continues it ($size, then $(part_size) bytes)"; explain; fi
    adb shell 'kill -9 $(pidof '"$PKG"')' 2> /dev/null || true
    sleep 5
    if [ -z "$(adb shell pidof "$PKG")" ]; then pass "nothing runs"; else fail "the app started again by itself"; explain; fi
    adb shell am start -W -n "$PKG/com.elvyn.app.MainActivity" > /dev/null
    moves "after opening the app" 60 "${before:-1}"
    adb shell input keyevent KEYCODE_HOME; sleep 15
    moves "in another app after that" 20
fi

echo "== The rest of the file"
slow off
for _ in $(seq 96); do if finished; then break; fi; sleep 5; done
if finished; then pass "it finished with the app closed"; else fail "it did not finish"; explain; fi
adb shell cmd statusbar expand-notifications; sleep 2; picture finished; adb shell cmd statusbar collapse
adb logcat -d >> "$OUT/logcat.txt"; adb logcat -c
phase downloaded 60

echo "== Importing a file"
phase import 60
adb shell input keyevent KEYCODE_HOME
for _ in $(seq 60); do if notes | grep -q "is on this phone now\. Load\|Importing "; then break; fi; sleep 1; done
if notes | grep -q "Importing "; then
    pass "an import is shown and goes on in another app"
    for _ in $(seq 60); do if notes | grep -q "is on this phone now\. Load"; then break; fi; sleep 3; done
fi
if notes | grep -q "is on this phone now\. Load"; then pass "it finished there"; else fail "the import did not finish"; explain; fi

echo "== Cancel in the notification"
adb shell pm clear "$PKG" > /dev/null
[ "$sdk" -lt 33 ] || adb shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS
adb logcat -c
slow on
phase download 180
adb shell input keyevent KEYCODE_HOME; sleep 2
# The screen can only be read while nothing on it moves. Without a connection this notification waits.
if [ "$sdk" -lt 34 ]; then online disable; fi
adb shell cmd statusbar expand-notifications; sleep 3
picture shade; look shade
if ! tap shade "Cancel"; then
    # Folded below the notifications of Android itself.
    tap shade "Expand" "Qwen3.5-2B" || true
    picture shade; look shade; if ! tap shade "Cancel"; then
        fail "no Cancel in the notification"
        grep -oE '(text|content-desc)="[^"]+"' "$OUT/shade.xml" | head -40
        explain
    fi
fi
sleep 4
online enable
if notes | grep -qE "Downloading|Waiting"; then fail "the notification is still there"; else pass "Cancel ends the download and its notification"; fi
adb shell cmd statusbar collapse
sleep 5
if adb shell dumpsys activity services "$PKG" | grep -qE "ServiceRecord.*(TransferService|DownloadJobService)"; then fail "a service still runs"; else pass "nothing keeps running"; fi
phase nothing 30
grep -E "FATAL EXCEPTION|did not then call|ForegroundService.*Exception" -A12 "$OUT/logcat.txt" | head -60 && fail "the app crashed" || pass "no crash"
exit $result
