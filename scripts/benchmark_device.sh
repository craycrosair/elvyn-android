#!/usr/bin/env bash
# Reproducible Coco Pocket AI Android device benchmark & verification harness.
# Measures real cold startup, meminfo (PSS/RSS/Native/Java heap), thermal status, and gfxinfo.
# Never fabricates results; writes raw stdout to a timestamped log directory.
set -euo pipefail

PKG="${1:-com.elvyn.app.debug}"
ACT="${2:-com.elvyn.app.MainActivity}"
RUNS="${RUNS:-3}"
OUT_DIR="docs/benchmark_runs/$(date +%Y%m%d_%H%M%S)"

if ! adb devices | grep -q $'\tdevice$'; then
  echo "ERROR: No connected ADB device found. Connect Nothing Phone (2a) Plus or LDPlayer first." >&2
  exit 1
fi

mkdir -p "$OUT_DIR"
echo "Device probe -> $OUT_DIR/device.txt"
{
  echo "date=$(date -Iseconds)"
  echo "pkg=$PKG"
  adb shell getprop ro.product.model
  adb shell getprop ro.build.version.release
  adb shell getprop ro.build.version.sdk
  adb shell getprop ro.product.cpu.abilist
  adb shell cat /proc/meminfo | head -n 5
} > "$OUT_DIR/device.txt"

echo "Cold startup benchmark ($RUNS runs) -> $OUT_DIR/cold_start.txt"
: > "$OUT_DIR/cold_start.txt"
for i in $(seq 1 "$RUNS"); do
  adb shell am force-stop "$PKG"
  sleep 1
  echo "=== RUN $i ===" >> "$OUT_DIR/cold_start.txt"
  adb shell am start -W -n "$PKG/$ACT" >> "$OUT_DIR/cold_start.txt"
  sleep 2
done

echo "Memory baseline -> $OUT_DIR/meminfo_idle.txt"
adb shell dumpsys meminfo "$PKG" > "$OUT_DIR/meminfo_idle.txt"

echo "Thermal snapshot -> $OUT_DIR/thermal.txt"
{
  adb shell dumpsys thermalservice | grep -E "Current Status|mValue" || true
  adb shell "cat /sys/class/thermal/thermal_zone*/temp 2>/dev/null" | head -n 20 || true
} > "$OUT_DIR/thermal.txt"

echo "GFX jank reset -> run chat scroll + streaming manually, then run:"
echo "  adb shell dumpsys gfxinfo $PKG framestats > $OUT_DIR/gfxinfo.txt"
adb shell dumpsys gfxinfo "$PKG" reset > /dev/null

echo "Capture done. Next manual steps for model/inference benchmarks:"
echo "  1. Load Qwen3.5-2B Q4_K_M & Qwen3-1.7B Q4_K_M across PERFORMANCE / BALANCED / EFFICIENCY."
echo "  2. Run 3 identical multi-turn prompts and record footer metrics (loadMs, TTFT, prefill, reused, decode tok/s, peak RSS)."
echo "  3. Background Coco Pocket AI for 2 minutes, return, confirm READY_RESIDENT without reload."
echo "  4. Run 'adb shell dumpsys meminfo $PKG > $OUT_DIR/meminfo_loaded.txt'."
echo "  5. Test 'Unload Model' and 'Unload & Exit' and confirm VmRSS drop."
echo "  6. Test Factory Reset on a disposable profile and record FactoryResetReport."
