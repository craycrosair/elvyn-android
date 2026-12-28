#!/usr/bin/env python3
"""Fails when a screen shows a word that only the people who build the app know, or a text that cannot be translated (T-070).

Technical names belong in the Details of a card, in the Technical details of Settings and in the logs.
"""
import pathlib
import re
import sys
from xml.etree import ElementTree

ROOT = pathlib.Path(__file__).resolve().parent.parent
APP = ROOT / "app/src/main/kotlin/com/elvyn/app"
TEXTS = ROOT / "app/src/main/res/values/strings.xml"
SCREENS = [APP / f"{n}.kt" for n in (
    "OnboardingScreen", "ChatScreen", "LibraryAndAgentScreens", "ProjectsAndMemoryScreens", "SettingsScreen",
    "MainActivity", "PhotoViews", "NightViews", "OfferedActionCard", "LockScreen", "LicensesScreen",
)]
WORDS = re.compile(
    r"\bGGUF\b|SQLCipher|llama\.cpp|Keystore|idempoten|prefill|KV[ -]cache|inference|flash wear|NAND|\bSAF\b|Tier 0"
    r"|\bresident\b|evict|\bdecod|native (memory|runtime)|digest|\bMiB\b|\bGiB\b", re.I)

problems = [
    f"{TEXTS.relative_to(ROOT)}: {node.get('name')} uses a word that only the people who build the app know: {''.join(node.itertext())}"
    for node in ElementTree.parse(TEXTS).getroot() if WORDS.search("".join(node.itertext()))
]
# A sentence written into a screen would stay English in every other language.
for path in SCREENS:
    for number, line in enumerate(path.read_text().splitlines(), 1):
        if "mono = true" in line or line.lstrip().startswith(("//", "*", "/*")):
            continue
        for text in re.findall(r'\bText\(\s*"((?:[^"\\]|\\.)*)"|(?:Action|Label|Pill|Switch)\(\s*"((?:[^"\\]|\\.)*)"', line):
            if re.search(r"[A-Za-z]{3}", re.sub(r"\$\{[^}]*\}|\$\w+|Coco Pocket AI|RESET|SHA-256", "", "".join(text))):
                problems.append(f"{path.relative_to(ROOT)}:{number}: this text belongs into strings.xml: {''.join(text)}")
if problems:
    sys.exit("\n".join(problems))
print("ok: the screens use plain words, and their texts are in strings.xml")
