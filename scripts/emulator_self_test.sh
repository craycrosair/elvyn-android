#!/usr/bin/env bash
# Runs the SQLCipher tests and drives the optimised app from first start to factory reset on a connected emulator.
# Build first: ./gradlew :app:assembleRelease :core:database:assembleDebugAndroidTest -Pelvyn.abis=x86_64 -Pelvyn.selfTest=true
# Everything the test app holds is deleted. It installs beside a real ELVYN, never over it.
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
    adb shell am start -W -n "$PKG/com.elvyn.app.selftest.SelfTestActivity" --es phase "$1" > /dev/null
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

echo "== App, first start"
adb uninstall "$PKG" > /dev/null 2>&1 || true
adb install "$APK" > /dev/null
run_phase first 2400 || result=1

adb shell am start -W -n "$PKG/com.elvyn.app.MainActivity" > /dev/null
sleep 6
adb exec-out screencap -p > "$OUT/chat.png"

echo "== App, after Android closed it"
adb shell am force-stop "$PKG"
run_phase second 900 || result=1

adb shell am start -W -n "$PKG/com.elvyn.app.MainActivity" > /dev/null
sleep 6
adb exec-out screencap -p > "$OUT/fresh-start.png"
adb shell pidof "$PKG" > /dev/null || { echo "The app is not running at the end"; result=1; }
exit $result
