#!/usr/bin/env bash
# Fills the app of an older version, installs this version over it, and checks that nothing is lost.
# Usage: scripts/emulator_upgrade_test.sh <older self-test APK> <newer self-test APK>, with an emulator connected.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."

PKG=com.elvyn.app.selftest
OUT=build/emulator-upgrade-test
TAG=ElvynSelfTest
mkdir -p "$OUT"

# Each build runner signs with a key of its own, and Android takes an update only with the same key.
SIGN="$(ls -d "$ANDROID_HOME"/build-tools/*/ | sort -V | tail -1)apksigner"
KEY="$(mktemp -d)/upgrade.jks"
keytool -genkeypair -keystore "$KEY" -storepass upgrade -alias upgrade -keyalg RSA -dname CN=upgrade-test 2> /dev/null
cp "$1" "$OUT/old.apk"; cp "$2" "$OUT/new.apk"
for apk in old new; do "$SIGN" sign --ks "$KEY" --ks-pass pass:upgrade "$OUT/$apk.apk"; done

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
}

echo "== The older version"
adb uninstall "$PKG" > /dev/null 2>&1 || true
adb install "$OUT/old.apk" > /dev/null
adb shell dumpsys package "$PKG" | grep -m1 versionName
run_phase first 1500
grep -q "DONE phase=first" "$OUT/first.txt" || { echo "The older version did not finish"; exit 1; }

echo "== This version over it"
adb shell am force-stop "$PKG"
adb install -r "$OUT/new.apk" > /dev/null
run_phase upgraded 600
if ! grep -q "DONE phase=upgraded failures=0" "$OUT/upgraded.txt"; then
    grep -E "FATAL EXCEPTION|AndroidRuntime|libc    :|DEBUG   :" -A25 "$OUT/logcat-upgraded.txt" | head -80 || true
    exit 1
fi

echo "== The name on the home screen"
adb shell cmd package resolve-activity --brief -c android.intent.category.LAUNCHER "$PKG" | tail -1
adb shell input keyevent KEYCODE_HOME; sleep 2
adb shell input swipe 540 1900 540 500 300; sleep 3
adb exec-out screencap -p > "$OUT/apps.png"
