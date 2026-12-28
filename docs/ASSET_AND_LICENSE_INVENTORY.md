# Asset and Licence Inventory

**Coco Pocket AI has no project licence. The owner has not made that decision**, so no `LICENSE` file exists and none should be added without them. Until then nobody else has permission to reuse the code.

## Tracked assets

| Path | Type | Origin | Ownership / licence | Suitable to track | Attribution |
|---|---|---|---|---|---|
| `design-reference/elvyn-design-reference-pack/brand/` | SVG, PNG: icons, mascot, 14 glyphs | The pack's README names the owner's `elvyn-os` repository, commit `a34fedd` | Stated ELVYN-original; no licence file | Yes | None known |
| `design-reference/…/screenshots/` | 12 PNG renders plus index | Compose Desktop harness | Same. All images were viewed: they show made-up demo data, no personal content | Yes | None |
| `design-reference/…/source-reference/` | Kotlin, XML, ADR | Same | Same | Yes | None |
| `design-reference/…/tokens/`, `guide/`, `tools/` | JSON, CSS, Markdown, Python | Same | Same | Yes | None |
| `app/src/main/res/drawable`, `mipmap-anydpi` | Launcher vectors | Ported from the pack; monochrome layer derived from the mascot path | Same | Yes | None |
| `core/designsystem/` mascot, halftone, glyphs | Kotlin drawing code | Ported from the pack; 10 AI glyphs added in the same style | Same | Yes | None |
| `gradle/wrapper/gradle-wrapper.jar`, `gradlew*` | Build tool | Gradle 9.5.0, checksum verified | Apache-2.0 | Yes | Keep headers |

No fonts, audio, photos or third-party icon sets are included. The app uses system fonts.

## Referenced, not stored

| Item | Licence |
|---|---|
| llama.cpp checkout | MIT, fetched by script |
| Model weights | Per model: Apache-2.0, MIT, Llama 3.2 Community Licence, or Gemma Terms. The user downloads them; the app shows a licence note |
| Two owner PDFs and `AGY_START_HERE.md` | Mentioned in older instructions, never present in this workspace |

Library licences: [DEPENDENCY_INVENTORY](DEPENDENCY_INVENTORY.md).

## Before distributing the app

The source became public on 2026-12-27 at the owner's request, with items 1 and 2 still open.

1. Owner chooses a project licence.
2. Owner confirms ownership of the mascot and brand assets.
3. Done: Settings > Open-source licences shows the notices in `app/src/main/assets/licenses.txt` (AUD-019). Update that file when a dependency is added or removed.
