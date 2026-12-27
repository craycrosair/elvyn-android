# Screenshots: what each one shows

These are renders of the Elvyn Companion screens made on 2026-12-13 with a Compose Desktop harness
from the app's real screen code and fake device data. They are not captures from a phone: the
Android app has not been built or run on a device yet. Width 824 px (a ~412 dp phone at 2x).

| File | Screen | What to look at |
|---|---|---|
| `first-run.png` | Devices, first launch | Large title + one-line promise, mascot with halftone, speech bubble with a suggestion chip ("Open Pairing ›") and paging dots, command bar ("Tell Elvyn what to do"), two empty states written as instructions, one full-width primary button at the bottom. The empty-state line still says "open Companion"; the on-device app was renamed "Phone Link" after this render. |
| `home.png` | Dashboard (connected) | Device name as title, firmware version subtitle, green status dot with a plain sentence ("Connected, 14 ms on your network"), mascot + greeting bubble, 2-column tool tiles (glyph in a tinted box, title, one line), "Now" panel of label/value Fact rows with honest units ("about 75%, 3.98 V"). |
| `wifi.png` | Wi-Fi | Back control; subtitle states the safety rule; an attention card with a small worried mascot ("Answer on the Cardputer"); network rows with signal bars, signal in words + channel, lock glyph; a text action in the section header ("Look again"); a form with inset fields, "Show password" link, a disabled primary until filled, a footnote on where the password goes; a destructive quiet button with danger border at the bottom. |
| `diagnostics.png` | Diagnostics | Live readings and a recent-history section, device log, firmware image facts, a shareable report; subtitle states that nothing leaves the phone unless shared. |
| `backup.png` | Backup | Back up flow: what will be copied and where; sizes and warnings in place. |
| `restore.png` | Backup, restore step | Summary card with counts (new / same / different) and a footnote promising it never deletes; a "Replace these?" list with checkboxes and a "None" text action; the primary button names the exact result ("Restore 2 files"); Cancel as a quiet button. |
| `firmware.png` | Firmware | "Running now" fact card (version, build date, ESP-IDF, slot in mono, started by), files ready on the card with Remove in danger colour, prepare-an-update section. |
| `firmware-staged.png` | Firmware, update staged | Success state with a small mascot, numbered install steps in accent numerals, a footnote that admits what has not been tested on hardware, two quiet buttons. |
| `hacking.png` | Hacking Mode (locked) | Authorised-use framing in the subtitle, tools grouped by where they run (On the Cardputer / From this phone / Needs add-on hardware / Not included), status colour per tool, "Passive" pill. |
| `hacking-open.png` | Hacking Mode (after confirming) | Same screen once authorised use is confirmed: Wi-Fi survey and IR library sections open. |
| `moods.png` | Mascot moods | Elvyn's six moods left to right as drawn by the app's mascot code. Mood order in code: IDLE, CONTENT, CURIOUS, SLEEPY, FOCUSED, WORRIED. |
| `app-icon.png` | Launcher icon | The adaptive icon under a circle mask and a rounded-square mask. Vector sources are in `../brand/`. |
