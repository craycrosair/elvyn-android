# Languages

The screens follow the language of the phone. From Android 13 on, Android's settings also offer a language for this app alone (Settings > Apps > Coco Pocket AI > Language). What the model writes does not depend on this: it answers in the language it is asked in, as well as it can.

| Language | Folder | State |
|---|---|---|
| English | `values` | The source. Plain words, checked by `scripts/plain_words.py`. |
| Hindi | `values-hi` | **Draft.** Written by an AI. Nobody who grew up with the language has read it yet. |
| Malayalam | `values-ml` | **Draft.** Written by an AI. Nobody who grew up with the language has read it yet. |

## Add or correct a language

1. Copy `app/src/main/res/values/strings.xml` to `values-xx`, leave out `app_name`, and translate the texts. Keep every `%1$s`. The order inside a sentence may change.
2. Add a line to `app/src/main/res/xml/locales_config.xml`.
3. Run the unit tests. `LanguagesTest` fails when a text or a place for a name is missing.

## In the code

- A text for the reader: `say(R.string.name, …)`. With a number in it: `sayMany(R.plurals.name, count, …)`.
- English stays in the code for what a model reads, what is stored and compared, the logs, and technical facts under Show details.

## Coco's own voice

It speaks English and Hindi, and 29 languages that the screens do not have. It does not speak Malayalam; the phone's own voice reads that. `SpokenNumbers` writes numbers as words in English and Hindi only (ADR-050). The Hindi number words need a reader too.

## Still English

- The reasons that the inner parts give for an error, for example "There is not enough space on this phone". They come from modules without resources.
- Reminders, timers, "Remember …" and "Forget …": the app understands these only in English, so their cards are English too.
- The descriptions of tools and skills, the notes on the open-source licences, and the technical details in Settings.
