# Asset and Licence Inventory

**Coco Pocket AI has no project licence. The owner has not made that decision**, so no `LICENSE` file exists and none should be added without them. Until then nobody else has permission to reuse the code.

## Tracked assets

| Path | Type | Origin | Ownership / licence | Suitable to track | Attribution |
|---|---|---|---|---|---|
| `design-reference/elvyn-design-reference-pack/brand/` | SVG, PNG: icons, mascot, 14 glyphs | The pack's README names the owner's `elvyn-os` repository, commit `a34fedd` | Stated ELVYN-original; no licence file | Yes | None known |
| `design-reference/…/screenshots/` | 12 PNG renders plus index | Compose Desktop harness | Same. All images were viewed: they show made-up demo data, no personal content | Yes | None |
| `design-reference/…/source-reference/` | Kotlin, XML, ADR | Same | Same | Yes | None |
| `design-reference/…/tokens/`, `guide/`, `tools/` | JSON, CSS, Markdown, Python | Same | Same | Yes | None |
| `core/designsystem/src/main/res/drawable-nodpi/coco_*.webp` | 16 pictures of Coco: head, faces, poses | Made by the owner with Gemini, 2026-12-28; cut out, scaled and, on two poses, a pale line on a shoe painted over. No metadata. The originals are not in this repository | Provided by the owner for this app and its public repository; no licence chosen | Yes | None known |
| `core/designsystem/src/main/res/raw/coco_depth_*` | How near each part of a picture of Coco is, for the tilt | Computed from the same pictures with Depth Anything V2 Small (Apache-2.0; the model is not in the app), then corrected by hand | Same | Yes | None known |
| `app/src/main/res/drawable-nodpi/ic_launcher_*.webp`, `drawable/ic_coco_status.xml` | Launcher icon and status bar icon | Made from the same pictures | Same | Yes | None known |
| `app/src/main/res/drawable/ic_launcher_background.xml`, `mipmap-anydpi` | Launcher vectors | Written for this app, in the blue of the pack | Same as the pack | Yes | None |
| `core/designsystem/` halftone, glyphs | Kotlin drawing code | Ported from the pack; 10 AI glyphs added in the same style | Same as the pack | Yes | None |
| `gradle/wrapper/gradle-wrapper.jar`, `gradlew*` | Build tool | Gradle 9.5.0, checksum verified | Apache-2.0 | Yes | Keep headers |

No fonts, audio, photographs or third-party icon sets are included. The app uses system fonts.

## Referenced, not stored

| Item | Licence |
|---|---|
| llama.cpp checkout | MIT, fetched by script |
| Model weights | Per model: Apache-2.0, MIT, Llama 3.2 Community Licence, or Gemma Terms. The user downloads them; the app shows a licence note |
| Coco's own voice (Supertonic 3) | BigScience OpenRAIL-M, with rules on use that go with every copy. Downloaded by the user, who sees the rules first; full text in the app under Licences (ADR-050) |
| Picture maker | MiniT2I: MIT by its page and code. T5 encoder and Marqo checker: Apache-2.0. The user downloads them. The JAX upload of the few-step weights is tagged "other" without a text: ask the makers before a public release (ADR-051) |
| Two owner PDFs and `AGY_START_HERE.md` | Mentioned in older instructions, never present in this workspace |

Library licences: [DEPENDENCY_INVENTORY](DEPENDENCY_INVENTORY.md).

## Before distributing the app

The source became public on 2026-12-27 at the owner's request, with items 1 and 2 still open.

1. Owner chooses a project licence.
2. Owner confirms the rights to the brand assets and to Coco. Coco was made with an AI picture tool: check its terms, and whether such pictures can be protected where the app is sold.
3. Done: Settings > Open-source licences shows the notices in `app/src/main/assets/licenses.txt` (AUD-019). Update that file when a dependency is added or removed.
