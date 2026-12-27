# ADR-0006: Elvyn as the companion app's face, and a design system drawn from the mascot

**Status:** accepted; the app module is not compiled in CI yet (GitHub Actions is blocked by
billing), so `:app` is unverified on a device. The persona module and the drawn screens are
tested and rendered off-device, as described below.

## Context
The owner asked for the Android companion to use Elvyn OS's mascot, to take its theme from the
mascot, and to feel like a product from a large company, with an interactive companion named
Elvyn. The firmware already has the mascot (Elgotchi: `components/elvyn_ui/src/elgotchi.c`, a
64x64 mask in `elgotchi_art.c`, moods CONTENT, CURIOUS, SLEEPY, IDLE). The owner also supplied a
reference picture: a jet-black spiky creature with large white crescent eyes, an electric-blue
(#1B00FF) edge glow and collar, and blue and black halftone dots around it.

Constraints from the brief stay in force: no mandatory cloud, no hidden telemetry, nothing
marked done that isn't, and Hacking Mode only for authorized use.

## Decision
1. **One mascot, two renderers.** The phone draws Elvyn as a vector traced from the firmware's
   own mask (`tools/make_elgotchi_path.py` writes `MascotPath.kt`), styled after the reference.
   The firmware's art is not changed. The phone's eye positions follow the reference, so the two
   differ in detail; they share the silhouette, the moods and the palette.
2. **Persona is offline and honest.** A plain JVM module, `android/persona`, turns facts the app
   already holds (link state, battery, Wi-Fi signal, SD card, open app, a question waiting on the
   Cardputer) into Elvyn's mood and lines. Problems come before greetings. There is no language
   model, no network call and no memory beyond the current state. The command bar parses a few
   plain-words commands locally ("open files", "type hello", "how is it doing") and answers
   anything else with what it can do. Elvyn never claims an action happened before it did: typing
   is reported as "typing", and anything the firmware lacks gets a plain "can't" instead of a
   dead end.
3. **Two phone-only moods**, FOCUSED and WORRIED, join the firmware's four. The Cardputer never
   shows them.
4. **Design system from the reference:** ink black surfaces lit from the top edge (rim light),
   electric blue #1B00FF for fills with white text on it, a lighter #9A92FF for blue text so it
   stays readable on black, the halftone as the only texture, large titles, drawn stroke icons
   instead of emoji or an icon font. Tokens live in `ui/Tokens.kt`; components in `ui/Theme.kt`.
5. **Motion respects the phone's setting.** With animations turned off in Android's settings,
   Elvyn holds still.
6. **Launcher icon** is generated from the same outline (`tools/make_launcher_icon.py`): Elvyn in
   ink on an electric-blue field, centred within the 66 dp circle every launcher mask keeps.
7. The owner's reference picture is not committed; only colours and measurements taken from it.

## Verification available here
- `:persona` unit tests (moods, line order, commands, answers).
- The mascot, theme, glyphs and the Home, Devices and Wi-Fi screens are type-checked and
  rendered to PNG with Compose Desktop outside the repository, with stand-ins for the few Android
  classes they touch. This caught one real defect (text without an explicit colour drew black).
- Not verified: the Android build itself, behaviour on a phone, and the icon on real launchers.

## Consequences
- Every screen's copy now speaks as Elvyn in a few places, so wording changes go through
  `Persona.kt` and its tests.
- A future voice or AI assistant would be a separate, opt-in decision; this ADR does not add one.
