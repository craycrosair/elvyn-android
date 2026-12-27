#!/usr/bin/env python3
"""Prints what takes the space in an APK, so size changes are measured and not guessed.

Usage: apk_size_report.py APK [--top N] [--budget BYTES]
"File" is what an entry adds to the APK, "unpacked" its size once extracted. With --budget, exits 1 when the
APK is larger. Standard library only.
"""
import argparse
import os
import sys
import zipfile
from collections import defaultdict


def category(name):
    if name.startswith("lib/"):
        return "native " + name.split("/")[1]
    if name.endswith(".dex"):
        return "code (dex)"
    if name.startswith("assets/"):
        return "assets"
    if name == "resources.arsc" or name.startswith("res/"):
        return "resources"
    if name.startswith("META-INF/") or name.startswith("BUNDLE-METADATA/"):
        return "metadata"
    return "other files from libraries"


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("apk")
    parser.add_argument("--top", type=int, default=25)
    parser.add_argument("--budget", type=int)
    args = parser.parse_args()

    total = os.path.getsize(args.apk)
    with zipfile.ZipFile(args.apk) as apk:
        entries = apk.infolist()
    groups = defaultdict(lambda: [0, 0, 0])
    for e in entries:
        g = groups[category(e.filename)]
        g[0] += e.compress_size
        g[1] += e.file_size
        g[2] += 1

    print(f"{os.path.basename(args.apk)}: {total:,} bytes, {len(entries)} entries")
    print(f"{'group':<28}{'file':>14}{'unpacked':>14}{'entries':>9}")
    for name, (packed, unpacked, count) in sorted(groups.items(), key=lambda kv: -kv[1][0]):
        print(f"{name:<28}{packed:>14,}{unpacked:>14,}{count:>9}")
    overhead = total - sum(e.compress_size for e in entries)
    print(f"{'zip headers and alignment':<28}{overhead:>14,}")
    print(f"\nLargest {args.top} entries")
    for e in sorted(entries, key=lambda e: -e.compress_size)[: args.top]:
        print(f"{e.compress_size:>12,} {e.file_size:>12,}  {e.filename}")

    if args.budget is not None and total > args.budget:
        print(f"\nFAIL: {total:,} bytes is over the budget of {args.budget:,}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
