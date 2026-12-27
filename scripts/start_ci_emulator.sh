#!/usr/bin/env bash
# Installs and starts an x86_64 emulator without a window on a GitHub runner, and waits until Android is up.
# Usage: scripts/start_ci_emulator.sh <system image, such as "system-images;android-34;default;x86_64">
set -euo pipefail
IMAGE="$1"
# The two tools look in different places unless they are told.
export ANDROID_AVD_HOME="$HOME/.android/avd"
export PATH="$ANDROID_HOME/platform-tools:$ANDROID_HOME/cmdline-tools/latest/bin:$PATH"
LOG="${RUNNER_TEMP:-/tmp}/emulator.log"

yes | sdkmanager --licenses > /dev/null || true
for try in 1 2 3; do # A download of a system image can break off.
    if sdkmanager "platform-tools" "emulator" "$IMAGE" > /dev/null; then break; fi
    if [ "$try" = 3 ]; then exit 1; fi
done
echo 'KERNEL=="kvm", GROUP="kvm", MODE="0666", OPTIONS+="static_node=kvm"' | sudo tee /etc/udev/rules.d/99-kvm.rules
sudo udevadm control --reload-rules && sudo udevadm trigger --name-match=kvm
mkdir -p "$ANDROID_AVD_HOME"
echo no | avdmanager create avd --name test --package "$IMAGE" --device pixel_7 > /dev/null
nohup "$ANDROID_HOME/emulator/emulator" -avd test -no-window -no-audio -no-boot-anim -no-snapshot \
    -gpu swiftshader_indirect -cores 4 -memory 6144 -partition-size 8192 > "$LOG" 2>&1 &
emulator=$!
for _ in $(seq 140); do
    if [ "$(timeout 10 adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ]; then
        adb shell settings put global window_animation_scale 0
        exit 0
    fi
    kill -0 "$emulator" 2>/dev/null || break
    sleep 3
done
tail -40 "$LOG"
exit 1
