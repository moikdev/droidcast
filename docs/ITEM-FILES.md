# Quicklinks and snippets as separate files

Move only quicklinks or only snippets between Droidcast, Tinycast and Raycast. Tracked in [#236](https://github.com/moikdev/droidcast/issues/236).

**The formats were checked with made-up files only.** No file here was written by Tinycast or Raycast, and no file from Droidcast was opened in either app. Tinycast's formats come from its source code, Raycast's from [its manual](https://manual.raycast.com/quicklinks.md).

## Import

Run **Import quicklinks** or **Import snippets**, or open **Settings → Backup → Choose files to preview…**. All three accept the same files, and you can choose several at once:

| File | From |
| --- | --- |
| JSON list of quicklinks | Tinycast, Raycast, Droidcast |
| JSON list of snippets | Raycast, Droidcast |
| Markdown snippet (`.md`) | Tinycast |
| ZIP file of Markdown snippets | Droidcast, or a zipped Tinycast snippets folder |

The files open in the [import preview](FOREIGN-IMPORT.md). Nothing is saved until you apply it, cancelling changes nothing, and importing a file twice adds nothing the second time. **Show what is not imported** lists what is left out and why:

- Links that Droidcast's quicklinks refuse, such as folder paths, and quicklinks and snippets turned off in Tinycast
- Entries that the files list more than once, and entries that are neither a quicklink nor a snippet
- A Markdown file whose settings block can't be read
- Icons Droidcast doesn't have, and the Mac app a quicklink opened in. The quicklink itself is imported

A single file can also be a backup, so the button works if you choose one by mistake. With several files, each must be one of those in the table. A damaged JSON or ZIP file stops the whole import, and the message names it.

## Export

| Command | File | For |
| --- | --- | --- |
| **Export quicklinks** | JSON | Tinycast's and Raycast's import |
| **Export snippets for Raycast** | JSON | Raycast's import |
| **Export snippets for Tinycast** | ZIP | Unpack it into Tinycast's snippets folder. Tinycast has no import for a JSON file of snippets |

The same three are on the Backup page. Files contain readable text, so choose where you save them.

Droidcast reads its own files back unchanged: names, links, text, keywords, aliases, icons, pins and what is hidden from main search. Only the ids are new, so keyboard shortcuts and usage are not part of a file. Use a [backup](BACKUP.md) for those.

- Quicklinks to files and folders are left out, because only this device can open them. The message after the export counts them.
- The search text `{query}` is written as `{argument}`, which is what Tinycast and Raycast call it.
- A quicklink that opens in a chosen Android app is written as its plain link.
- What the other apps have no field for, such as the alias, the chosen app and the exact form of the link, is in an extra `droidcast` entry. Tinycast's source ignores fields it doesn't know. Whether Raycast does was not checked.
- That exact form is used only while it still says the same as the visible link, so a link you edit in the file wins.

## Icons

Droidcast draws icons from the set it already bundles for extensions, under Raycast's names. A Raycast icon name keeps its icon. A Tinycast symbol becomes the icon that looks like it, and an export writes that symbol too when there is one. Six of the symbols in Tinycast's editor have no match: `graduationcap`, `newspaper.fill`, `briefcase.fill`, `paperplane.fill`, `arrow.branch` and `fork.knife`.

Several symbols share an icon, so a symbol can change on its way from Tinycast to Droidcast and back.

## Limits

| Limit | Value |
| --- | --- |
| One file, and the unpacked size of a ZIP file | 32 MiB |
| Files in a ZIP file | 50,000 |
| JSON nesting | 64 levels |
| One text | 131,072 characters |
| Quicklinks, snippets | 2,000 of each |
| All imported text | 4 MiB |

An export has no limit of its own. If a library is larger than an import accepts, the preview lists what didn't fit.

Files are read in the background and can be cancelled, also while the app that holds the file doesn't answer. JSON is recognized by its content. A Markdown file is recognized by its name, because it can hold any text. Entries in a ZIP file are read in memory and never written to storage.

## Not implemented

- Raycast's encrypted export and Tinycast's `.tinycast` archive are [read](FOREIGN-IMPORT.md) but not written.
- Notes, clips and custom commands as Tinycast or Raycast files. Notes have [their own Markdown import and export](NOTES.md).

## Verified on Android

Real captures from the API 36 tablet emulators, driven through Android's own file picker. Phone captures use the same emulators at 1080×2340 and 420 dpi. The quicklinks and snippets come from made-up files that were copied to Downloads first. The German and Russian screens were looked at as well, the other languages were not.

| Find the command | Preview | What is left out |
| --- | --- | --- |
| ![Import quicklinks in the palette](screenshots/item-files/tablet-commands.png) | ![Preview of a quicklink file](screenshots/item-files/tablet-preview.png) | ![Reasons for what is left out](screenshots/item-files/tablet-skipped.png) |

| Backup page | After an export |
| --- | --- |
| ![Buttons for separate files](screenshots/item-files/tablet-backup-page.png) | ![Count of exported quicklinks](screenshots/item-files/tablet-exported.png) |

| Phone, a JSON and a Markdown file together | Phone, 200% font |
| --- | --- |
| ![Snippet preview on a phone](screenshots/item-files/phone-preview.png) | ![Buttons at 200%](screenshots/item-files/phone200-backup-page.png) |
