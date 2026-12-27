# Elvyn design reference pack

Everything a Debian desktop app needs to match the look and quality of Elvyn Companion.

Read in this order:
1. `screenshots/INDEX.md` and the 12 screenshots: the target.
2. `guide/DESIGN_AND_QUALITY_GUIDE.md`: the visual language, layouts, component states, empty /
   loading / error states, copy tone, motion, accessibility, and a Linux desktop checklist
   (GTK4/libadwaita, HiDPI, dark/light, keyboard, .desktop, icons, AppStream, Debian packaging).
3. `tokens/`: the values.
   - `elvyn-tokens.json`: every colour, type size, spacing, radius, size and motion value, each with
     the source file it was read from, plus a list of what the code does not define.
   - `elvyn-tokens.css`: the same as CSS custom properties.
   - `elvyn-gtk4-libadwaita.css`: the palette mapped onto libadwaita's named colours, plus Elvyn
     component classes (not run against GTK here; check it in your app).
4. `brand/`: app icon (SVG + PNG 16–512), the Android adaptive layers as SVG, the mascot
   silhouette, and the 14 line glyphs as symbolic SVGs.
5. `source-reference/`: the original Kotlin/XML the values come from (tokens, theme components,
   glyph drawing, mascot drawing and motion, persona copy, launcher icon, ADR-0006).
6. `tools/`: `make_assets.py` (rebuilds `brand/` from the repo) and `contrast.py` (WCAG ratios).

Provenance: `craycrosair/elvyn-os`, branch `feature/elvyn-companion`, commit `a34fedd`, read on
2026-12-14. Nothing in the repo was changed.

Limits worth knowing:
- The screenshots are off-device renders of the real screen code; the Android app has not yet
  been built or run on a phone.
- Elvyn has a dark palette only.
- The tertiary text colour (`#656879`) is below WCAG AA for small text; the guide says how to fix
  it rather than copy it.
