# ELVYN Original Design Integration Audit

**Authoritative source:** `elvyn-design-reference-pack (1).zip` (SHA-256 `47db0d51f2c4216a8f767ca1d50e1f70c1a1e65afe8a6765c1fc4e12c8496409`), extracted to tracked `design-reference/elvyn-design-reference-pack/` (71 archive entries: 10 directories, 61 files). Never packaged in APK.

## 1. Source files inspected
- `README.md`, `guide/DESIGN_AND_QUALITY_GUIDE.md`, `screenshots/INDEX.md`
- All 12 screenshots inspected visually: `first-run.png`, `home.png`, `moods.png`, `app-icon.png`, `wifi.png`, `diagnostics.png`, `backup.png`, `restore.png`, `firmware.png`, `firmware-staged.png`, `hacking.png`, `hacking-open.png`
- `tokens/elvyn-tokens.json`, `tools/contrast.py`
- `source-reference/Tokens.kt`, `Theme.kt`, `Glyph.kt`, `Persona.kt`, `themes.xml`, `ic_launcher_background.xml`, `ic_launcher_foreground.xml`, `0006-companion-design-and-persona.md`
- `source-reference/mascot/{ElvynMascot,ElvynHero,Halftone,MascotPath}.kt`

## 2. Faithful porting vs. intentional AI-domain adaptations
| Element | Ported faithfully | Documented adaptation |
|---|---|---|
| Palette | Exact dark-only ink tokens (`#0A0A0E`, `#020203`, `#131419`, `#1B1C23`, `#24252E`, `#262833`, `#EDEDF3`, `#9B9DAD`, `#1B00FF`, `#9A92FF`, `#4A38FF`, `#2B1BFF`, `#F2C46D`, `#FF7A86`, `#6FE3B8`) | Added `Elvyn.TertiaryReadable = #84889B` (WCAG AA: 5.62 / 5.23 / 4.83:1) replacing `#656879` (3.58 / 3.34 / 3.08:1) on small essential labels & footnotes |
| Depth / lighting | No shadows anywhere; `Modifier.raised()` top 2.5% gradient + `rimLight()` 1 dp fading border | — |
| Mascot since 2026-12-28 | Halftone and the rule that it is only behind the mascot | Replaced by Coco, made of the owner's pictures (ADR-047). The row below describes the mascot before that |
| Mascot & halftone | Verbatim `MascotPath.kt`, `Halftone.kt` (ONLY behind mascot), `ElvynMascot.kt` (all 6 moods, blink, double-blink, gaze wander, hop, sweat, snore), `ElvynHero.kt` | Respects `Settings.Global.ANIMATOR_DURATION_SCALE == 0f` reduced motion |
| Persona copy | Same honest, problems-first voice & mood mapping | Rewritten strictly for local AI domain (`ElvynPersona.aiLines`); zero Cardputer/pairing/SD-card copy |
| Glyphs | All 14 verbatim glyphs from `Glyph.kt` (`REMOTE`, `FILES`, `SETTINGS`, `WIFI`, `EXIT`, `LINK`, `PLUS`, `LOCK`, `CHECK`, `PULSE`, `BACKUP`, `CHIP`, `SHIELD`, `QR`) | Added 10 matching line glyphs on identical 24-unit / 1.9 stroke / round cap+join geometry (`CHAT`, `SEND`, `STOP`, `MEMORY`, `SEARCH`, `COPY`, `BRANCH`, `RETRY`, `TRASH`, `DOC`) — enabled removing `material-icons-extended`! |
| Launcher icon | Verbatim `ic_launcher_background.xml` & `ic_launcher_foreground.xml` in `mipmap-anydpi/ic_launcher*.xml` | Fixes `MissingApplicationIcon` lint warning |
| Typography | System sans (`displaySmall` 34/40 -0.8sp, `titleMedium` 16/22, `bodyMedium` 14/20, `labelMedium` 12 uppercase +0.8sp) + system monospace | No bundled font invented |

## 3. Visual verification status
- **Source parity:** Code-ported line-for-line against real reference ZIP sources.
- **On-device screenshot parity:** **NOT DEVICE-VERIFIED / NOT VISUAL VERIFIED** until rendered and captured on the physical Nothing Phone (2a) Plus (12 reference PNGs are off-device Compose Desktop renders, not physical phone evidence).
