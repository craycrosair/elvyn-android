#!/usr/bin/env bash
# Checks that an APK is the test version for phones and nothing else, and prints what it is.
# Usage: scripts/check_test_version.sh <apk> <name given to -Pelvyn.testVersion>
set -euo pipefail
APK="$1"; NAME="$2"
TOOLS=$(find "$ANDROID_HOME/build-tools" -mindepth 1 -maxdepth 1 | sort -V | tail -1)
fail() { echo "FAIL $1"; exit 1; }

badging=$("$TOOLS/aapt2" dump badging "$APK")
grep -E "^(package|minSdkVersion|sdkVersion|targetSdkVersion|application-label:|application-debuggable|native-code|uses-permission|launchable-activity)" <<< "$badging" || true
grep -q "^package: name='com.elvyn.app.test' .*versionName='[^']*-test.$NAME'" <<< "$badging" || fail "package or version"
grep -q "^application-label:'Coco Pocket AI Test'" <<< "$badging" || fail "label"
grep -q "^native-code: 'arm64-v8a'$" <<< "$badging" || fail "processor type"
if grep -q "application-debuggable" <<< "$badging"; then fail "debuggable"; fi

"$TOOLS/apksigner" verify --verbose --print-certs "$APK" | grep -E "^Verif|Signer #1 certificate (DN|SHA-256)|scheme"
"$TOOLS/zipalign" -c -P 16 4 "$APK" || fail "alignment"

work=$(mktemp -d); trap 'rm -rf "$work"' EXIT
unzip -q "$APK" -d "$work"
if grep -qa "ElvynSelfTest" "$work"/classes*.dex || [ -e "$work/assets/selftest" ] ||
    "$TOOLS/aapt2" dump xmltree --file AndroidManifest.xml "$APK" | grep -qi "selftest"; then fail "the self-test is in it"; fi
if find "$work" \( -name '*.gguf' -o -name '*.jks' -o -name '*.keystore' -o -name '*.db' \) | grep -q .; then fail "a model, key or database is in it"; fi
ls -l "$work/lib/arm64-v8a"
echo "SIZE $(stat -c %s "$APK")"
echo "SHA256 $(sha256sum "$APK" | cut -d' ' -f1)"
echo "PASS this is the test version for phones"
