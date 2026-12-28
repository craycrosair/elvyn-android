# How Coco makes pictures

The decision and what was rejected: ADR-051. Code: `core/inference/src/main/cpp/elvyn_pictures.cpp` (the model),
`elvyn_picture_files.cpp` (the files), `Pictures.kt` (Kotlin side), and in `:app` `PictureWish`, `PictureTurn`, `PictureViews`.

## The way of one picture

1. `PictureWish.of` decides whether a message asks for a picture. "Make a picture" in the plus menu says so without words.
2. A clearly sexual request ends here (`PictureWish.isUnfit`).
3. Text in another script goes to the loaded chat model, which writes one English sentence. The request check runs again on that.
4. `InferenceCoordinator.alone` waits for the engine. If fewer than 700 MiB are free, the chat model is unloaded, and `ElvynContainer.bringModelBack` loads it again after 8 seconds or with the next message.
5. The text encoder (T5, 16 layers, through llama.cpp) turns up to 256 tokens into rows of numbers.
6. MiniT2I starts from noise of 512 x 512 x 3 numbers and makes the picture in four steps. It works on the points themselves, so there is no separate decoder.
7. A small vision model looks at the result. From 0.4 on it counts as unfit, and the points are deleted inside the engine.
8. The picture is stored as a JPEG in the encrypted database, like a photo of the user. The chat model is told only what was asked for.

Everything is freed after each picture. A Stop is heard between two of about 73 parts of the work, and so is the heat of the phone.

## The files

| Downloaded | Size | From |
|---|---:|---|
| Text encoder | 108,448,000 B | `lox9973/MiniT2I-B-16-MF-compact` |
| Its tokenizer | 2,424,069 B | the same |
| Image model | 521,840,072 B | the same |
| Checker | 22,404,720 B | `Marqo/nsfw-image-detection-384` |

Each has its SHA-256 in `ModelCatalog.PICTURES`. The phone writes two GGUF files from them (58,685,472 and 317,543,392 B; the big
matrices in 8 bits) and deletes the downloads. A file with another `coco.pictures.format` is refused.

## Checks

- `elvyn_pictures_test`: a tiny model with made-up numbers goes the whole way. Its picture is compared with PyTorch, by `scripts/picture_reference.py`.
- `scripts/check_picture_model.sh`: the real files, on an ARM server in CI. With a list of requests it writes the pictures.
- `scripts/emulator_picture_test.sh`: the real download and real pictures in the optimised app.

## Limits

- 512 x 512 points only. Words inside a picture are often misspelled, and numbers of things are often wrong.
- The model reads English. The checker looks for nudity only, and it can be wrong in both directions.
- Not run on a phone. See ADR-051 for what was measured where.
