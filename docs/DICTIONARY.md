# Dictionary

Look up English words without a network connection. Tracked in [#12](https://github.com/moikdev/droidcast/issues/12).

- Type `define` and a word in the palette, or run **Define word** and type there. An alias you give the command works the same way: with the alias `d`, type `d serendipity`. If you have something named exactly what you typed, such as a note called "Define scope", it stays above the definition.
- The page shows each spelling, its parts of speech, numbered senses, examples and similar words. The word stays in the search field, so another word is one edit away.
- A different form leads to its base word and says so: `children` shows child, `gave up` shows give up. A form that is also a word of its own, such as `running`, shows both.
- Case, accents, hyphens, extra spaces and surrounding punctuation do not matter: `co-operate` shows cooperate.
- A word that is not found lists close matches, starting with its likely base word. Choose one to look it up. A contraction leads to its full word only: `can't` offers can, `won't` offers will.

| Key | Touch | Does |
| --- | --- | --- |
| ↑ / ↓ | Tap a sense | Select a sense or a close match |
| Enter | Copy Definition / Look Up | Copy the selected definition, or look up the selected match |
| Ctrl+Enter | Actions | Copy the whole entry as plain text |
| Ctrl+K | Actions, or hold a sense | Copy the word or similar words, look up a similar word, search the web |
| Ctrl+L | Tap the field | Select the word to replace it |
| Esc | Back | Return to the previous word, then to the palette |

Enter does this while the word field has focus. On a focused button it presses that button, and right after typing it waits for the new word's page.

**Search the web** is the only action that leaves the device, and only when you choose it.

## Data

Definitions come from [Open English WordNet](https://en-word.net/) 2026 (CC BY 4.0), which builds on Princeton WordNet. The credit is shown under every page and in **License and attribution**, and both license texts ship in the app as `OEWN-LICENSE`.

`scripts/generate-dictionary.py` checks the release against the SHA-256 in [`third_party/open-english-wordnet/sources.json`](../third_party/open-english-wordnet/sources.json) and packs 128,063 headwords and 107,535 definitions into `dictionary.dict`. The file is 6.04 MB and adds about 6.2 MB to the APK with its code and license.

The file is sorted and split into compressed 32 KB blocks. Droidcast keeps only a list of the blocks in memory and reads the few that a lookup needs. It opens the file on the first lookup, never at start or while you type in the palette. Only the search for close matches reads every word, and it stops as soon as you type again. Every block has a checksum. If one is damaged, the page says that the dictionary can't be read.

## Differences from Tinycast

- Tinycast reads the dictionaries installed in macOS. Android has no shared dictionaries, so Droidcast brings one, in English only.
- WordNet covers nouns, verbs, adjectives and adverbs. It has no entries for words such as "the", "of" or "with", and no word origins. Droidcast leaves out its pronunciations.
- Enter copies the selected sense and keeps the page open. Tinycast copies the whole entry, which is Ctrl+Enter here, and closes.
- There is no separate thesaurus. Similar words are part of each sense.

## Not implemented

- A **Define** row under every search, as Tinycast's fallback offers.
- Opening the word in another dictionary app, and other languages.

## Verified on Android

Real captures from the API 36 tablet emulator, debug build of `4c114dc`. Phone captures use the same emulator at 1080×2340 and 420 dpi. Every word was typed in the app. The commit after that build only keeps the selected sense in view when the keyboard opens, which none of these captures show. The unreadable file comes from a separate build with a deliberately damaged `dictionary.dict`.

| Before (base branch): `define happy` | Palette | Definition |
| --- | --- | --- |
| ![Palette without a dictionary](screenshots/dictionary/before-tablet.png) | ![Define row in the palette](screenshots/dictionary/tablet-palette.png) | ![Definition with senses and similar words](screenshots/dictionary/tablet-definition.png) |

| Both readings of `running` | Close matches | Unreadable file |
| --- | --- | --- |
| ![Running as its own word and as a form of run](screenshots/dictionary/tablet-running.png) | ![Close matches for a misspelling](screenshots/dictionary/tablet-suggestions.png) | ![Message for a damaged dictionary](screenshots/dictionary/tablet-damaged.png) |

| Phone | Phone actions | Phone, 200% font |
| --- | --- | --- |
| ![Phone definition](screenshots/dictionary/phone-definition.png) | ![Phone actions](screenshots/dictionary/phone-actions.png) | ![Phone definition at 200%](screenshots/dictionary/phone200-definition.png) |
