#!/usr/bin/env bash
# Fast checks for rules the compiler cannot enforce. Run from anywhere; needs only git and grep.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."
fail=0

check_absent() { # description, matches
    if [[ -n "$2" ]]; then
        printf 'FAIL: %s\n%s\n' "$1" "$2"
        fail=1
    else
        echo "ok: $1"
    fi
}

SOURCES=(app/src/main core/*/src/main)

check_absent "network connections only in OfflineNetworkGate" \
    "$(grep -rnE '\.openConnection\(|okhttp|HttpClient|java\.net\.Socket|\bSocket\(|WebView' "${SOURCES[@]}" --include='*.kt' | grep -v '/OfflineNetworkGate.kt:' || true)"

check_absent "no process killing, shell execution or deprecated crypto" \
    "$(grep -rnE 'System\.exit|killProcess\(|Runtime\.getRuntime\(\)\.exec|ProcessBuilder\(|EncryptedSharedPreferences\(' "${SOURCES[@]}" --include='*.kt' | grep -vE '^[^:]+:[0-9]+:[[:space:]]*(\*|//)' || true)"

check_absent "no keys, weights, databases or packages tracked" \
    "$(git ls-files | grep -iE '\.(jks|keystore|p12|pfx|pem|gguf|safetensors|elvx|db|sqlite3?|apk|aab)$|(^|/)(local|keystore|signing)\.properties$|(^|/)\.env$' || true)"

check_absent "no tracked file over 1 MB" \
    "$(git ls-files -z | xargs -0 -r du -k -- | awk '$1 > 1024 {print $2}')"

python3 scripts/plain_words.py || fail=1

# start_test_version.sh runs only for a test version, so nothing else would notice that it taps a button of another name.
check_absent "start_test_version.sh knows the words on the screens" \
    "$(sed -nE 's/^(screen|tap) [a-z-]+ "([^"$]+)"$/\2/p' scripts/start_test_version.sh | sort -u \
        | while read -r words; do grep -qF ">$words<" app/src/main/res/values/strings.xml || echo "$words"; done)"

exit $fail
