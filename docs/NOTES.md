# Notes

Plain Markdown text with a native preview, file import and export, and a window of its own. Tracked in [#10](https://github.com/moikdev/droidcast/issues/10).

- **Create a note**, or choose a note, to write. Markdown is styled as you type, and the text itself stays plain Markdown.
- Notes save themselves. There is no Save or Discard. Back, Escape, Ctrl+S and Ctrl+Enter all save and leave.
- **Undo** and **Redo** are the way back from a change. An empty new note is not saved.
- **Preview** (Ctrl+Shift+E) switches between writing and the rendered note.
- A note without a title is listed by its first line. **Search notes** in the palette shows only notes.
- **Open the note window**, also in a note's Actions, starts a separate resizable task. Keep it in Recents, put it in split screen, or float it where the device offers freeform windows. It switches between notes, and always shows the same text as the palette. It needs no overlay permission, so it does not stay above other apps on a device without freeform windows.
- **Import notes** reads one or more files from Android's file picker. **Export note** writes one `.md` file, and **Export all notes** writes a ZIP with one `.md` file per note. Exports use the text as last typed.

## Writing

Headings, bold, italic, strikethrough, inline code, links, lists, tasks, quotes, code blocks and tables are styled in place. The Markdown markers stay visible in a dimmer color. **Format while typing** in the note options turns this off, together with the keys below.

| Key | Effect |
| --- | --- |
| Enter | Continues a list, task or quote. On an empty item it ends the list, or moves a nested item out |
| Tab, Shift+Tab | Moves a list item in or out. Numbered lists are numbered again |
| Backspace after a marker | Moves the item out, or removes the marker |
| `[]` and Space | Starts a task |
| Paste a web address over a selection | Makes the selection a link |
| Tap or click on `[ ]` | Ticks the task |

| Action | Shortcut |
| --- | --- |
| Bold, italic, inline code, link | Ctrl+B, Ctrl+I, Ctrl+E, Ctrl+K |
| Strikethrough, quote | Ctrl+Shift+X, Ctrl+Shift+B |
| Numbered, bullet, task list | Ctrl+Shift+7, 8, 9 |
| Heading 1, 2, 3, or text | Ctrl+Alt+1, 2, 3, 0 |
| Code block | Ctrl+Alt+C |
| Undo, redo | Ctrl+Z, Ctrl+Shift+Z or Ctrl+Y |
| Show or hide the formatting bar | Ctrl+Alt+T |
| In the note window: new note, switch note, close | Ctrl+N, Ctrl+P, Ctrl+W |

The formatting bar has the same actions for touch, and buttons to move a list item in or out. A button is lit when the cursor is in that kind of text, and pressing it again removes the formatting. When the bar is hidden, its place shows the number of words and characters. These keys work only in a note. With global shortcuts turned on, a shortcut you set for a command comes first.

While a keyboard is composing a word, as Chinese, Japanese and Korean keyboards do, Enter, Tab, Space and Backspace belong to the keyboard.

## Saving

A note is saved 300 ms after the last change, as in Tinycast, and at once when you leave it, hide its window or make a backup.

- Every change is also written to a separate copy right away. The copy is removed only after the saved note has reached the disk. If Android stops the app, the next start saves what the copy holds.
- If the note was changed by something else in the meantime, the copy becomes a new note with "(recovered)" in its title. It does not replace the newer text.
- If a note cannot be saved, for example because it is too long or storage is full, the reason is shown under the text. The text is kept, and saving is tried again.
- The palette and the note window edit the same text, so neither overwrites the other.
- Undo history is kept in memory until the app stops. It also survives rotation. There is no older version to return to after that, and a deleted note cannot be restored. Tinycast moves deleted notes to the Trash.

## Preview

Headings, bold, italic, strikethrough, inline code, bullet and numbered lists, task checkboxes, quotes, code blocks, tables, rules and links. Ticking a checkbox changes only that `[ ]` in the source, and is saved like any other change. A single line break stays a line break.

- HTML is shown as text and never runs.
- Nothing is loaded from the network. An image shows as a link with its description.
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

PERF

A line over 4,096 characters is not styled, because Android measures the whole line again for each style.

A file that matches an existing note's name and text is skipped. A different note with the same name gets a number. Files that cannot be imported are listed with the reason, and the others are still added. A note saved before these limits can be shortened but not extended past them.

Notes are part of a [backup](BACKUP.md), and its format is unchanged. Text that could not be saved, the undo history and the two note settings are not.

## Not implemented

Compared with Tinycast's notes on macOS:

- A folder of note files kept in step with the app, and importing a ZIP. Tinycast keeps every note as a file. Here notes are stored in the app.
- Hiding the Markdown markers outside the cursor's line, and drawing checkboxes, tables and code blocks while writing. Preview shows those.
- Opening a link from the text being written. Preview opens it.
- Finding text inside a note, and searching note text in the Switch note list. The palette does search note text.
- Restoring a deleted note.
- A window that always stays on top. That needs the permission to display over other apps.

## Verified on Android

Real captures from an API 36 tablet emulator, taken with the debug build just before `708c3b9`. The only app change after them closes the keyboard when a long note switches to its preview. Phone captures use the same emulator at 1080×2340 and 420 dpi. The note was imported through the system file picker, not seeded.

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

With the keyboard open, Back leaves the editor instead of only hiding the keyboard ([#165](https://github.com/moikdev/droidcast/issues/165)). The text is kept as a draft.
