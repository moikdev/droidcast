# Notes

Plain Markdown text with a native preview, file import and export, and a window of its own. Tracked in [#10](https://github.com/moikdev/droidcast/issues/10).

- **Create a note**, or choose a note, to write. **Preview** (Ctrl+E) switches between the source and the rendered note. **Save note** is Ctrl+S or Ctrl+Enter.
- Back and Escape leave without saving and keep the draft. With the keyboard open, the first Back only hides the keyboard. **Discard** drops it. A draft also survives rotation, leaving the app and Android stopping it, and it belongs to one note only. All new notes share one unsaved draft.
- **Open the note window**, also in a note's Actions, starts a separate resizable task. Keep it in Recents, put it in split screen, or float it where the device offers freeform windows. It switches between notes and shares drafts with the palette. It needs no overlay permission, so it does not stay above other apps on a device without freeform windows.
- **Import notes** reads one or more files from Android's file picker. **Export note** writes one `.md` file, and **Export all notes** writes a ZIP with one `.md` file per note. Long names are cut to what file systems accept, and names that Windows reserves, such as `CON`, get an underscore. Exports use the text as last typed, including unsaved changes.

## Preview

Headings, bold, italic, strikethrough, inline code, bullet and numbered lists, task checkboxes, quotes, code blocks, tables, rules and links. Ticking a checkbox changes only that `[ ]` in the source, and is saved with the note. The brackets need a space after them, as on GitHub. A single line break stays a line break.

- HTML is shown as text and never runs.
- A table cell shows its first 4,000 characters, and its first 40 links can be tapped. The rest stays in the note.
- A table with more than 40 columns shows as its Markdown text.
- Nothing is loaded from the network. An image shows as a link with its description, or the first 200 characters of its address when it has none.
- A link opens only after a tap, and only for `http`, `https`, `mailto` and `geo`. Any other kind is explained and stays closed.

## Limits

| What | Limit |
| --- | --- |
| Notes | 2,000 |
| Title | 512 characters |
| Text | 131,072 characters, the same as a backup |
| One imported file | 512 KiB, `.md`, `.markdown` or `.txt` |
| One import | About 4 million characters |
| Encoding | UTF-8, or UTF-16 with a byte order mark. Anything else is refused rather than guessed |

Notes over 16,384 characters are edited in Android's own text field, because Compose lays out the whole text again at every key. At the largest size a key took 85 ms of main-thread work instead of 315 ms before (debug build on an emulator). The label above the text is missing there.

A file that matches an existing note's name and text is skipped. A different note with the same name gets a number. Files that cannot be imported are listed with the reason, and the others are still added. That includes a file whose storage provider sends nothing for a minute. A note saved before these limits can be shortened but not extended past them.

Drafts stay on the device and are not part of a [backup](BACKUP.md). Saved notes are, and the backup format is unchanged.

## Not implemented

Compared with Tinycast's notes on macOS:

- Formatting while you type, a formatting bar, and continuing a list on Return. The source and the preview are separate views.
- Saving by itself. A draft is kept at every change, but the note changes when you save it.
- Word and character counts, and a title taken from the first line.
- A folder of note files kept in step with the app, and importing a ZIP.
- A window that always stays on top.

## Verified on Android

Real captures from an API 36 tablet emulator, taken with the debug build just before `708c3b9`. Later changes close the keyboard when a long note switches to its preview, and limit very long lines, tables and lists of links. These are not in the captures. Phone captures use the same emulator at 1080×2340 and 420 dpi. The note was imported through the system file picker, not seeded.

| Write | Preview, with Tent just ticked | Imported, one file refused |
| --- | --- | --- |
| ![Editing the Markdown source](screenshots/notes/tablet-edit.png) | ![Rendered note](screenshots/notes/tablet-preview-ticked.png) | ![Import report](screenshots/notes/tablet-import-report.png) |

| Draft after Android stopped the app | Note window in split screen | Switching notes there |
| --- | --- | --- |
| ![Restored draft](screenshots/notes/tablet-draft-after-kill.png) | ![Split screen](screenshots/notes/tablet-window-split.png) | ![Switch note menu](screenshots/notes/tablet-window-switch.png) |

| Phone | Quote, table, code, HTML and image | Note window on a phone | Phone, 200% font |
| --- | --- | --- | --- |
| ![Phone preview](screenshots/notes/phone-preview.png) | ![Other blocks](screenshots/notes/phone-preview-blocks.png) | ![Phone window](screenshots/notes/phone-window.png) | ![Preview at 200%](screenshots/notes/phone-200-preview.png) |

Freeform windows were not checked, because the emulator did not offer them.
