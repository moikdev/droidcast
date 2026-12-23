# Snippets

Reusable text with the changing parts filled in when you use it. Tracked in [#9](https://github.com/moikdev/droidcast/issues/9).

- **Create a snippet** opens the editor. Give it a name, the text, and an optional keyword such as `!sig`. **Insert placeholder…** adds a token at the cursor.
- Search by name, text or keyword, or run **Search snippets** to browse only snippets. An exact keyword ranks first.
- A snippet that needs nothing from you is copied at once. One with required arguments or `{selection}` opens its fields with a live preview, then **Copy snippet** (or Ctrl+Enter) copies exactly the text shown.
- Actions adds **Preview snippet**, **Copy template**, edit, pin, alias, keyboard shortcut and delete.

## Placeholders

The grammar follows Tinycast's snippet engine, so templates written for it keep their meaning. Anything unknown or malformed stays in the text as typed.

| Token | Result on Android |
| --- | --- |
| `{clipboard}` | Current clipboard text, read when the snippet opens |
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
| `{cursor}` | Removed. Android offers no way to place the cursor after you paste |

Values accept modifiers in order, as in `{clipboard | trim | uppercase}`: `uppercase`, `lowercase`, `trim`, `percent-encode`, `json-stringify`, `raw`. Clipboard text and typed values are never read as placeholders themselves.

## Limits

References expand five levels deep. A reference that would repeat an open snippet stays visible as text. An expansion stops with an explanation beyond 262,144 characters or 20,000 parts, which also bounds imported templates that multiply through nested references. Droidcast keeps up to 2,000 snippets of 131,072 characters each.

## Not implemented

- Droidcast does not watch what you type in other apps, so a keyword never expands by itself outside the palette. Pasting is up to you.
- Tinycast's Markdown snippet files and the encrypted Raycast export are not read yet ([#24](https://github.com/moikdev/droidcast/issues/24)).

Snippets stay on the device and are included in [backups](BACKUP.md) when you select them.
