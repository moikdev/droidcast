# Snippets

Reusable text with the changing parts filled in when you use it. Tracked in [#9](https://github.com/moikdev/droidcast/issues/9).

- **Create a snippet** opens the editor. Give it a name, the text, and an optional keyword such as `!sig`. **Insert placeholder…** adds a token at the cursor.
- Search by name, text or any part of the keyword, or run **Search snippets** to browse only snippets. An exact keyword ranks first.
- A snippet that needs nothing from you is copied at once. One with required arguments, which are marked **Required**, or `{selection}` opens its fields with a live preview, then **Copy snippet** (or Ctrl+Enter) copies exactly the text shown. The same screen opens when `{clipboard}` has no text to give, and says so.
- With [Paste into apps](PASTE-INTO-APP.md) turned on, Enter pastes the snippet into the app behind Droidcast instead, and Ctrl+Enter in the list copies it.
- With [snippet keywords](SNIPPET-EXPANSION.md) turned on, typing the keyword in another app replaces it with the text.
- Actions adds **Preview snippet**, **Copy template**, edit, pin, alias, keyboard shortcut and delete.

## Placeholders

The grammar follows Tinycast's snippet engine, so templates written for it keep their meaning. Anything unknown or malformed stays in the text as typed.

| Token | Result on Android |
| --- | --- |
| `{clipboard}` | Current clipboard text, read when the snippet opens. If its app marked it as sensitive, as password managers do, the copied snippet keeps that mark |
| `{clipboard offset=1}` | Earlier text from **Saved clips**. Android gives apps no clipboard history |
| `{selection}`, `{selectedText}` | Asks you for the text. Android does not share another app's selection with a launcher |
| `{date}` `{time}` `{datetime}` `{day}` | Captured when the snippet opens, in the device's language and 12/24-hour setting |
| `{date format="yyyy-MM-dd"}` | A `java.time` pattern |
| `{date locale="fr-FR"}` | Another language. Cannot be combined with `format` |
| `{time offset="+3h +30m"}` | Signed offsets: `m` minutes, `h` hours, `d` days, `M` months, `y` years |
| `{uuid}` | A new UUID for each token |
| `{argument}`, `{query}` | A field named Argument |
| `{argument name="To" default="team"}` | A named field. With a default it is optional |
| `{argument name="Tone" options="warm, brief"}` | A choice, starting on the first option |
| `{snippet:Name}`, `{snippet name="Name"}` | Another snippet, by name and then keyword |
| `{cursor}` | Removed when you copy or paste, since Android offers no way to place the cursor after a paste. When the keyword [expands in another app](SNIPPET-EXPANSION.md), the cursor goes here |

Values accept modifiers in order, as in `{clipboard | trim | uppercase}`: `uppercase`, `lowercase`, `trim`, `percent-encode`, `json-stringify`, `raw`. Clipboard text and typed values are never read as placeholders themselves.

## Limits

References expand five levels deep. A reference that would repeat an open snippet stays visible as text. An expansion stops with an explanation beyond 262,144 characters or 20,000 parts, which also bounds imported templates that multiply through nested references. The same message appears for a template with hundreds of thousands of characters inside broken placeholders. A snippet can ask for up to 40 arguments with 200 choices in total, counting the snippets it includes. Droidcast keeps up to 2,000 snippets of 131,072 characters each.

## Not implemented

- A single snippet cannot be left out when keywords [expand in other apps](SNIPPET-EXPANSION.md). That is off until you turn it on.
- Snippets come in with a whole [Tinycast backup or Raycast export](FOREIGN-IMPORT.md). A single Markdown snippet file can't be imported by itself ([#24](https://github.com/moikdev/droidcast/issues/24)).

## Verified on Android

Real captures from `Tinycast_Tablet_API_36_E`, a clone of the documented API 36 tablet emulator, on the debug build of `540b3ad`. Phone captures use the same emulator at 1080×2340 and 420 dpi; the 200% text ones use the `_C` clone. The filled tablet form, the copied notice and the snippet that asks for too many values are the debug build of `8476f4c` on the `_B` clone. The oversize and too-many-values examples were seeded into app storage, because typing them by hand is impractical.

| Choose | Fill in | Copied |
| --- | --- | --- |
| ![Snippet found by its keyword](screenshots/snippets/tablet-keyword.png) | ![Filled fields and preview](screenshots/snippets/tablet-filled.png) | ![Copied result](screenshots/snippets/tablet-copied.png) |

| Phone | Phone, 200% font | Too large to copy |
| --- | --- | --- |
| ![Phone fill-in](screenshots/snippets/phone-filled.png) | ![Phone fill-in at 200%](screenshots/snippets/phone200-filled.png) | ![Oversize explanation](screenshots/snippets/phone-error.png) |

| Asks for too many values |
| --- |
| ![Too many values explanation](screenshots/snippets/tablet-too-many.png) |

A notice about the last command closes when another one opens. Before, “Snippet saved” stayed over the choices, and taps on them did nothing until it timed out. Captured on `Tinycast_Tablet_API_36_D` (API 36), debug builds of `e29e068` and `c39adfc`.

| Before | After |
| --- | --- |
| ![Notice over the form](screenshots/snippets/notice-before.png) | ![Form with no notice](screenshots/snippets/notice-after.png) |

Snippets stay on the device and are included in [backups](BACKUP.md) when you select them.
