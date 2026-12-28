#!/usr/bin/env python3
"""Fails when a screen shows a word that only the people who build the app know (T-070).

Technical names belong in the Details of a card, in the Technical details of Settings and in the logs.
"""
import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
APP = ROOT / "app/src/main/kotlin/com/elvyn/app"
FILES = [
    *(APP / f"{n}.kt" for n in (
        "OnboardingScreen", "ChatScreen", "LibraryAndAgentScreens", "ProjectsAndMemoryScreens", "SettingsScreen",
        "MainActivity", "MainViewModel", "ModelTransfers", "PhotoViews", "NightViews", "ReplyService", "TransferServices",
        "GenerationSessionController", "SaveMessages", "Words",
    )),
    ROOT / "core/models/src/main/kotlin/com/elvyn/core/models/ModelCatalog.kt",
]
WORDS = re.compile(
    r"\bGGUF\b|SQLCipher|llama\.cpp|Keystore|idempoten|prefill|KV[ -]cache|inference|flash wear|NAND|\bSAF\b|Tier 0"
    r"|\bresident\b|evict|\bdecod|native (memory|runtime)|digest|\bMiB\b|\bGiB\b", re.I)
# Shown behind "Show details", in the Technical details of Settings, or written only to the security log.
TECHNICAL = re.compile(r"mono = true|^\s*\"(in \$\{st\.|threads<=)")


def literals(line):
    return re.findall(r'"((?:[^"\\]|\\.)*)"', line)


found = 0
for path in FILES:
    for number, line in enumerate(path.read_text().splitlines(), 1):
        if line.lstrip().startswith(("//", "*", "/*", "import")) or TECHNICAL.search(line):
            continue
        if path.stem == "ModelCatalog" and "licenseNote" not in line:  # the only text of the list that is shown
            continue
        for text in literals(line):
            if " " in text and WORDS.search(re.sub(r"\$\{[^}]*\}", "", text)):
                print(f"{path.relative_to(ROOT)}:{number}: {text}")
                found += 1
if found:
    sys.exit(f"{found} texts use words that only the people who build the app know")
print("ok: the screens use plain words")
