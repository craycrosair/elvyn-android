# Elvyn design and quality guide, for a Debian desktop app

Two kinds of content are marked throughout:

- **[Elvyn]** comes from the Elvyn Companion Android app (`craycrosair/elvyn-os`, branch
  `feature/elvyn-companion`, commit `a34fedd`). Exact values are in `../tokens/elvyn-tokens.json`
  with the file each one was read from.
- **[Linux]** is my recommendation for carrying that quality bar to a Linux desktop app
  (GTK4 + libadwaita assumed). It is not in Elvyn Companion.

Honesty note: the Companion screenshots are renders of the real screen code made off-device. The
Android app has not been compiled or run on a phone yet, so treat the screens as the design
target, not as proof of shipped behaviour.

---

## 1. Visual language [Elvyn]

- **Ink, not grey.** The page is near-black `#0A0A0E`; cards sit one step above at `#131419`,
  raised ones at `#1B1C23`. No shadows anywhere.
- **Rim light instead of elevation.** A raised surface gets (a) a fill that is 2.5% lighter at the
  top and fades to its own colour, and (b) a 1 px border that is white at 15% along the top edge and
  fades to 3% by 45% of the height. It reads like the mascot's lit edge.
- **One blue thing per screen.** Electric blue `#1B00FF` is only a fill (the main button, a
  checked box), always with white text (8.4:1). Blue text, links and icons use the lighter
  `#9A92FF` (7.5:1 on the page). `#1B00FF` as text on black is 2.3:1 and is never used that way.
- **Status colours are soft pastels:** good `#6FE3B8`, warning `#F2C46D`, danger `#FF7A86`, all
  above 6.7:1 on every surface. Destructive buttons keep the quiet style and only tint text and
  border.
- **The halftone is the only texture**, and only behind the mascot.
- **Drawn line icons**, 24-unit grid, stroke 1.9, round caps and joins, one colour. No emoji, no
  icon font. SVG copies: `../brand/glyphs/`.
- **The mascot is the product's face.** Elvyn appears large on the main screens, small (96–120)
  beside an attention or success message, with a mood that matches the message (`moods.png`:
  IDLE, CONTENT, CURIOUS, SLEEPY, FOCUSED, WORRIED).
- **Type is the system sans, set tight and large.** Titles 34/40 semibold with −0.8 tracking;
  body 14/20 and 16/23; section labels 12 px medium, uppercase, +0.8 tracking, in the tertiary
  colour. Monospace only for things a person might copy: paths, slots, ids.

## 2. Layout patterns

**[Elvyn]**
- One column, 18 px side gutter, everything in a scrolling list.
- Every screen opens the same way: `‹ Back` in accent (except the root), a big title (max two
  lines), one subtitle line that says what the screen is *and* its safety rule ("Saved on the
  Cardputer, and only after you say yes there").
- Content is grouped under uppercase section labels. A section label can carry one text action on
  the right ("Look again", "None").
- Groups are panels (radius 22, padding 18, 10 between children) or list rows (radius 14,
  padding 16×14).
- Tools are a 2-column grid of tiles (gap 12, min height 118): glyph in a 34 px tinted box
  (radius 11), title, one line of description. A tile the device can't do stays visible, greyed,
  with "Not in this firmware".
- Facts are label-left / value-right rows, values in plain words with units ("about 75%, 3.98 V",
  "-61 dBm, good").
- The main action is one full-width brand button at the end of the flow; secondary actions are
  quiet buttons of the same height (52).

**[Linux]**
- Use `AdwNavigationSplitView` (sidebar of places) or `AdwNavigationView` (pages pushed with a
  back button) instead of the phone's Back text link; the header bar carries the back button.
- Put page content in `AdwClamp` so line length stays readable on wide windows, and switch the
  tile grid between 2 and 3–4 columns with `AdwBreakpoint` (a `GtkFlowBox` works for the tiles).
- Keep the big title inside the page content (the header bar title can stay empty or show the
  title only after it scrolls away), because the large title is much of Elvyn's look.
- Map Elvyn groups to libadwaita widgets: panel → `.card` / `AdwPreferencesGroup`; fact row →
  `AdwActionRow` with a suffix label; section label → group title; primary button →
  `.suggested-action` + `.pill` or the `.elvyn-primary` class in `../tokens/elvyn-gtk4-libadwaita.css`.
- Support a narrow window (360 px wide) without horizontal scrolling, like the phone.

## 3. Components and their states [Elvyn]

| Component | Default | Disabled | Destructive / attention | Source |
|---|---|---|---|---|
| Primary button | brand fill, white 15 px semibold, radius 14, min height 52 | surfaceHigh fill, tertiary text | — | `Theme.kt PrimaryAction` |
| Quiet button | surface fill, 1 px line border | tertiary text | danger text + danger border at 55% | `Theme.kt QuietAction` |
| Panel / tile | raised surface, radius 22 | tile: grey icon box, "Not in this firmware" | — | `Theme.kt Panel, ToolTile` |
| Pill | colour text on the same colour at 14% | — | any status colour | `Theme.kt Pill` |
| Status dot | 8 px dot + secondary word | — | good / warning / danger | `Theme.kt StatusDot` |
| Speech bubble | gradient surfaceHigh→surface, radius 22, tail toward Elvyn, paging dots, optional suggestion chip | — | warning dot before the line when it needs attention | `ElvynHero.kt` |
| Dialog | surface container; title is a question with the item's name; body says the consequence | — | confirm text in danger ("Remove"), dismiss is a plain verb ("Keep") | `HackingScreen.kt`, `FilesScreen.kt` |
| Progress | linear, accent on a line-coloured track | — | failure text in danger below | `FilesScreen.kt` |
| Checkbox in a list | brand fill with white tick | — | — | `restore.png` |
| Text field | inset, darker than its panel, placeholder in tertiary | — | — | `wifi.png` |

Pressed colour `#24252E` exists as a token (Material's highest container). Hover and keyboard
focus states are **not defined** in the code (it is a touch app).

**[Linux]** add, for every interactive component: hover (a few percent lighter, e.g.
`mix(fill, white, 0.04)`), keyboard focus (a 2 px ring in accent `#9A92FF`, which libadwaita draws
for you if you don't override `outline`), pressed (`#24252E`), and disabled. Test each with the
keyboard only.

## 4. Empty, loading and error states [Elvyn]

- **Empty states are instructions, not apologies.** "No paired devices yet." then, where there is
  something to do, the exact steps: "No other Elvyn devices seen. On the Cardputer, open … and
  press Enter to turn it on." Shown inside a normal panel in the secondary colour, under its
  section label, so the layout doesn't jump when data arrives.
- **Errors say what failed, in danger colour, where it failed**: a "Could not read" section on
  Diagnostics, a danger line under a failed transfer, "Pairing did not finish" with the WORRIED
  mascot. Warnings (too large, survey failed) use the warning colour.
- **Loading is stated in words and shown with a linear bar**: "Reaching Cardputer…", "Sending
  notes.txt". There are no spinners or skeleton screens in the code.
- **Success is specific**: "Ready to install. Copied to the card and checked against the file on
  this phone", followed by numbered next steps.
- **Things not yet done are never shown as done**; untested behaviour gets a footnote
  ("…this hasn't been tried on hardware yet").

**[Linux]** `AdwStatusPage` for whole-page empty/error states (icon = a symbolic glyph or the
mascot outline), `AdwToast` for transient results ("Saved", "Copied"), `AdwBanner` for a
persistent problem (offline, permission missing), `GtkProgressBar` styled with the accent, and
`AdwSpinner` (libadwaita ≥ 1.6) only where no progress fraction is known.

## 5. Copy tone [Elvyn]

From `Persona.kt` and the screen strings:
- Plain, short, second person; Elvyn speaks in the first person ("Hi, I'm Elvyn. Let's pair your
  Cardputer.").
- **Problems before greetings.** The first line shown is the most important one.
- **Say the rule where it applies**: privacy and safety promises go in subtitles and footnotes
  ("Nothing leaves this phone unless you share it", "it never deletes anything").
- **Buttons name the outcome**: "Restore 2 files", "Ask the Cardputer to save it", "Pair a
  Cardputer". An ellipsis means another step follows ("Forget the saved Wi-Fi…").
- **Honest numbers**: "about 75%" when it's an estimate; units always shown.
- **"Can't" over dead ends**: a missing feature is shown and labelled, not hidden.
- Sentence case everywhere except the uppercase section labels.

## 6. Motion [Elvyn]

- Motion belongs to the mascot: breathing 2200 ms (ease cubic-bezier(0.4, 0, 0.2, 1), reversing),
  blink 120 ms every 2.4–5.6 s (1 in 5 is a double blink), eyes wander every 1.8–4.2 s on a soft
  spring (damping 0.75, stiffness 200), a hop of 130 ms up and a bouncy spring down
  (damping 0.32, stiffness 380).
- The speech line changes with a 220 ms fade + 260 ms slide up; the old line fades in 120 ms.
- Everything stops when the system asks for reduced motion.
- Screen transitions, press feedback and list animations are **not customised**; the platform
  defaults are used.

**[Linux]** use `AdwTimedAnimation` / `AdwSpringAnimation` with the same numbers; both already
respect the `gtk-enable-animations` setting, which is GNOME's reduced-motion switch. Keep the
platform's page transitions.

## 7. Accessibility

**[Elvyn]** contrast measured from the tokens (WCAG ratio, `../tools/contrast.py`):

| Foreground | on page `#0A0A0E` | on surface `#131419` | on surfaceHigh `#1B1C23` |
|---|---|---|---|
| Text `#EDEDF3` | 16.95 | 15.77 | 14.56 |
| Dim `#9B9DAD` | 7.36 | 6.85 | 6.32 |
| Accent `#9A92FF` | 7.46 | 6.94 | 6.41 |
| Danger `#FF7A86` | 7.89 | 7.34 | 6.77 |
| Warning `#F2C46D` | 12.13 | 11.29 | 10.42 |
| Good `#6FE3B8` | 12.57 | 11.70 | 10.80 |
| **Faint `#656879`** | **3.58** | **3.34** | **3.08** |
| Brand `#1B00FF` (as text) | 2.34 | 2.18 | 2.01 |
| White on Brand | 8.43 | | |

- The Faint colour is used for 12 px section labels and footnotes, which **fails WCAG AA
  (4.5:1)**. This is a real gap in the Companion, not something to copy as-is.
- The mascot has a content description with its mood; the speech bubble is a polite live region
  and a button; buttons are at least 52 tall; small text links get 8×6 extra hit padding.

**[Linux]**
- Raise the tertiary colour until it reaches 4.5:1 on every surface it sits on (check with
  `tools/contrast.py`), or use it only for non-essential decoration.
- Set accessible names (`accessible-label`) on icon-only buttons and the mascot; use
  `GtkAccessible` roles correctly; announce state changes the way the live region does.
- Every action reachable by keyboard; logical focus order; Enter = default action in dialogs, Esc
  closes; visible focus ring.
- Test with Orca, with Large Text on, at 1× and 2× scale, and with High Contrast on (libadwaita
  provides a high-contrast stylesheet; make sure your custom CSS doesn't break it — guard custom
  colours behind a check of `Adw.StyleManager.high_contrast` if needed).

## 8. Linux desktop quality checklist [Linux]

**Toolkit and look**
- [ ] GTK4 + libadwaita (the closest match to Elvyn's single-column, large-title style). Load
      `tokens/elvyn-gtk4-libadwaita.css` at application priority. *That file has not been run
      against GTK here; check it in your app.*
- [ ] Dark/light: Elvyn defines **only a dark palette**. Either set
      `Adw.StyleManager.color_scheme = FORCE_DARK` (on-brand, simplest), or design a light palette
      deliberately. Don't auto-invert the dark one.
- [ ] HiDPI: use SVG / symbolic icons everywhere; test at 100%, 200% and a fractional scale
      (125% or 150%); no bitmaps for UI chrome.
- [ ] Window: remembers its size, has a sensible minimum (360×… for a narrow layout), and
      adapts with breakpoints instead of clipping.

**Keyboard and behaviour**
- [ ] Full keyboard operation; Ctrl+Q quits, Ctrl+W closes a window, Ctrl+, opens preferences,
      Ctrl+? shows a shortcuts window, F10 opens the main menu.
- [ ] Destructive actions confirm with an `AdwAlertDialog` worded like Elvyn's ("Remove X?" /
      consequence / Remove in red / Keep).
- [ ] Long work runs off the main thread with visible progress and a way to cancel.
- [ ] No telemetry, no account, offline by default (Elvyn's own promise).
- [ ] Strings through gettext so the app can be translated.

**Packaging polish**
- [ ] A reverse-DNS application id used everywhere (binary's GApplication id, desktop file
      name, icon name, metainfo id). Pick yours; the templates below use `APP_ID` as the
      thing to replace.
- [ ] `.desktop` file, passes `desktop-file-validate`.
- [ ] Icons installed to `/usr/share/icons/hicolor/scalable/apps/APP_ID.svg` and
      `…/symbolic/apps/APP_ID-symbolic.svg`; PNGs (16–512) are optional for older menus. Ready-made
      files: `../brand/app-icon-rounded.svg`, `../brand/png/`.
- [ ] AppStream metainfo with summary, description, screenshots, releases, `content_rating`,
      `developer`, `url`s and `branding` colours; passes `appstreamcli validate`.
- [ ] Debian packaging: `debian/` built with debhelper, `lintian` clean, `copyright` in DEP-5
      format, a man page if there is a CLI, `Depends` generated by `${shlibs:Depends}`.
- [ ] Optional: a Flatpak manifest if you also want to ship on Flathub.

Templates (replace `APP_ID`, names and URLs; nothing here is from Elvyn):

```ini
# APP_ID.desktop
[Desktop Entry]
Type=Application
Name=Your App
Comment=One line that says what it does
Exec=your-app %U
Icon=APP_ID
Terminal=false
Categories=Utility;
StartupNotify=true
DBusActivatable=true
```

```xml
<!-- APP_ID.metainfo.xml -->
<?xml version="1.0" encoding="UTF-8"?>
<component type="desktop-application">
  <id>APP_ID</id>
  <metadata_license>CC0-1.0</metadata_license>
  <project_license>YOUR-LICENSE</project_license>
  <name>Your App</name>
  <summary>One line that says what it does</summary>
  <developer id="YOUR-REVERSE-DNS"><name>Your name</name></developer>
  <description><p>Two or three plain sentences, in the Elvyn tone.</p></description>
  <launchable type="desktop-id">APP_ID.desktop</launchable>
  <branding>
    <color type="primary" scheme_preference="dark">#1B00FF</color>
    <color type="primary" scheme_preference="light">#9A92FF</color>
  </branding>
  <screenshots>
    <screenshot type="default"><image>https://…/main.png</image><caption>Main window</caption></screenshot>
  </screenshots>
  <content_rating type="oars-1.1"/>
  <releases><release version="0.1.0" date="YYYY-MM-DD"/></releases>
</component>
```

## 9. Brand assets [Elvyn → Linux]

- `brand/app-icon-rounded.svg`, `app-icon-circle.svg`: the Android launcher icon (radial blue
  `#3A22FF → #0E0570`, Elvyn in ink with an accent rim and white crescent eyes), rebuilt as SVG
  from the app's own vector files. `brand/png/` has it at 16–512 px.
- `brand/icon-adaptive-*.svg`: the two full-bleed Android layers, unchanged.
- `brand/mascot-outline*.svg`: Elvyn's silhouette (64×64) from `MascotPath.kt`, which is traced
  from the firmware's own mask. The face, glow and moods are drawn in code
  (`source-reference/mascot/ElvynMascot.kt`); port that drawing if the desktop app needs a live
  mascot.
- `brand/glyphs/elvyn-*-symbolic.svg`: the 14 app glyphs, a line-for-line translation of
  `Glyph.kt`, using `currentColor` so GTK can recolour them as symbolic icons.
- **[Linux] note:** on Android Elvyn fills about half the icon because launchers crop to a
  66-unit circle. Desktop icons are not cropped, so at 16–32 px the mascot is small. Consider a
  desktop-only variant with Elvyn scaled up (your call; I haven't changed the art).

## 10. Not defined in the Elvyn code (decide these yourself)

- A light palette.
- Elevation / shadow values (by design: depth is the rim light).
- A named spacing scale (the values used in practice are listed in the tokens).
- Hover and keyboard-focus styles.
- Screen-transition, press and list animation timings.
- Spinners or skeleton loaders.
- A custom typeface (it uses the system sans).
- `themes.xml` also defines `#5ED6B4` as `accent`, but nothing uses it; ignore it.
