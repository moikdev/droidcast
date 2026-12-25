# Notes

Plain Markdown text with a native preview, file import and export, and a window of its own. Tracked in [#10](https://github.com/moikdev/droidcast/issues/10).

- **Create a note**, or choose a note, to write. Markdown is styled as you type, and the text itself stays plain Markdown.
- Notes save themselves. There is no Save or Discard. Back and Escape save and leave. With the keyboard open, the first Back only hides the keyboard. So do Ctrl+S and Ctrl+Enter in the palette. In the note window these two only save.
- **Undo** and **Redo** are the way back from a change. An empty new note is not saved.
- **Preview** (Ctrl+Shift+E) switches between writing and the rendered note.
- A note without a title is listed by its first line. **Search notes** in the palette shows only notes.
- **Find in this note** (Ctrl+F) finds and replaces text in the open note.
- **Delete** moves a note to **Recently deleted notes**, where it can be restored for 30 days.
- **Open the note window**, also in a note's Actions, starts a separate resizable task. Keep it in Recents, put it in split screen, or float it where the device offers freeform windows. It switches between notes, and always shows the same text as the palette. It needs no overlay permission, so it does not stay above other apps on a device without freeform windows.
- **Import notes** reads one or more files from Android's file picker. **Export note** writes one `.md` file, and **Export all notes** writes a ZIP with one `.md` file per note. Long names are cut to what file systems accept, and names that Windows reserves, such as `CON`, get an underscore. Exports use the text as last typed.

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
| Tap or click on a link | Opens it, unless the cursor is in the same line |

| Action | Shortcut |
| --- | --- |
| Bold, italic, inline code, link | Ctrl+B, Ctrl+I, Ctrl+E, Ctrl+K |
| Strikethrough, quote | Ctrl+Shift+X, Ctrl+Shift+B |
| Numbered, bullet, task list | Ctrl+Shift+7, 8, 9 |
| Heading 1, 2, 3, or text | Ctrl+Alt+1, 2, 3, 0 |
| Code block | Ctrl+Alt+C |
| Find in this note, next match, previous match | Ctrl+F, Ctrl+G, Ctrl+Shift+G |
| Undo, redo | Ctrl+Z, Ctrl+Shift+Z or Ctrl+Y |
| Show or hide the formatting bar | Ctrl+Alt+T |
| In the note window: new note, switch note, close | Ctrl+N, Ctrl+P, Ctrl+W |

The formatting bar has the same actions for touch, and buttons to move a list item in or out. A button is lit when the cursor is in that kind of text, and pressing it again removes the formatting. When the bar is hidden, its place shows the number of words and characters. These keys work only in a note. With global shortcuts turned on, a shortcut you set for a command comes first.

A keyboard that is composing a word, as Chinese, Japanese and Korean keyboards do, gets Enter, Tab, Space and Backspace first.

As in Tinycast, a tap in the line that has the cursor moves the cursor, so a link there can be edited. For a named link, the name opens it and its address does not. Links open only for `http`, `https`, `mailto` and `geo`. They do not open here while **Format while typing** is off, or in a line over 4,096 characters. Preview opens those.

## Find and replace

**Find in this note** is in the note options and on Ctrl+F, in the palette and in the note window.

- The bar shows which match you are on and how many there are. Every match on the screen is marked, and the current one also has an outline.
- Enter goes to the next match and Shift+Enter to the previous one. After the last match it starts again at the first.
- Upper and lower case are the same. Accents are not: "creme" does not find "crème".
- The arrows button in the bar shows **Replace with**. **Replace** changes the current match and goes to the next one. **Replace all** is one step for Undo. While this row is open, the formatting bar is hidden.
- Escape or Back closes the bar first, and then the note. The last match stays selected. With the keyboard open, the first Back hides the keyboard. On Android 8 it then takes one Back more, here and in the note itself, because Android 8 reports a hidden keyboard as still shown.
- The bar is for writing. From Preview, Ctrl+F goes back to the text.

Tinycast shows the find bar of macOS, which also has Replace.

**Switch note** (Ctrl+P in the note window) finds words in titles and in the text of notes. Every word must be there, and here neither case nor accents matter. Notes with the words in their title come first. A list shows up to 200 notes found by their text.

## Recently deleted notes

Tinycast moves a deleted note to the Mac's Trash. Android has no Trash for the data of an app, so Droidcast keeps deleted notes itself. The command **Recently deleted notes** lists them, newest first.

- The text of a deleted note stays on this device for 30 days, and anyone who can open Droidcast can restore and read it. After that it is erased, the next time Droidcast starts or the list opens. The days go by the clock of the device. If the clock was ahead when a note was deleted and is then set back, its 30 days start again.
- **Restore note** puts the note back with its pin, alias and keyboard shortcut. Links and home screen icons for the note work again. If something else uses the alias or the keyboard shortcut by then, the note comes back without it and Droidcast says so.
- If the note is already back with other text, for example from a backup, the deleted one becomes a separate note.
- A text that was too long to save comes back as an unsaved draft, with the reason under the text, as it was before.
- **Erase now** and **Erase all** delete the file with the text. Droidcast keeps no other copy. The storage is not overwritten, so this is the same as deleting any file on Android.
- Search, the Switch note list and backups leave deleted notes out.
- Notes that a backup removes with Replace do not go to this list.
- If the copy cannot be stored, for example because storage is full, the note is not deleted.

## Saving

A note is saved 300 ms after the last change, as in Tinycast, and at once when you leave it, hide its window or make a backup.

- Every change is also written to a separate copy right away. The copy is removed only after the saved note has reached the disk. If Android stops the app, the next start saves what the copy holds.
- If the note was changed by something else in the meantime, the copy becomes a new note with "(recovered)" in its title. It does not replace the newer text.
- If a note cannot be saved, for example because it is too long or storage is full, the reason is shown under the text. The text is kept, and saving is tried again.
- The palette and the note window edit the same text, so neither overwrites the other.
- Undo history is kept in memory until the app stops. It also survives rotation. There is no older version to return to after that.

## Preview

Headings, bold, italic, strikethrough, inline code, bullet and numbered lists, task checkboxes, quotes, code blocks, tables, rules and links. Ticking a checkbox changes only that `[ ]` in the source, and is saved like any other change. The brackets need a space after them, as on GitHub. A single line break stays a line break.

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

Typing in a note of the largest size took 18 to 52 ms of main-thread work for each key in the middle of the text, and 5 to 20 ms at its end. A note of 1,000 characters took 7 to 17 ms. Notes over 16,384 characters took 85 ms before. These are debug builds on a shared, busy tablet emulator, so they show the size of the difference and not the speed of a real device. Only the lines on and near the screen are styled.

In a note of the largest size, with the find bar open and thousands of matches, a key took 52 to 62 ms of main-thread work, a new search 30 to 34 ms, the next match 14 to 15 ms and Replace all 139 to 183 ms. The text itself is searched in the background.

A line over 4,096 characters is not styled, because Android measures the whole line again for each style.

A file that matches an existing note's name and text is skipped. A different note with the same name gets a number. Files that cannot be imported are listed with the reason, and the others are still added. That includes a file whose storage provider sends nothing for a minute. A note saved before these limits can be shortened but not extended past them.

Notes are part of a [backup](BACKUP.md), and its format is unchanged. Text that could not be saved, the undo history and the two note settings are not.

## Not implemented

Compared with Tinycast's notes on macOS:

- A folder of note files kept in step with the app, and importing a ZIP. Tinycast keeps every note as a file. Here notes are stored in the app.
- Hiding the Markdown markers outside the cursor's line, and drawing checkboxes, tables and code blocks while writing. Preview shows those.
- A window that always stays on top. That needs the permission to display over other apps.

## Verified on Android

Find, replace, Switch note and Recently deleted notes are real captures of the debug build at `60703922`. The tablet is an API 36 emulator, and the phone is the same emulator at 1080×2340 and 420 dpi. Android 8 is an API 26 phone emulator. The notes were typed in the app, not seeded.

| Find | Replace | After Replace all |
| --- | --- | --- |
| ![Find bar with marked matches](screenshots/notes-find-restore/tablet-find.png) | ![Replace row](screenshots/notes-find-restore/tablet-replace.png) | ![Three replaced](screenshots/notes-find-restore/tablet-replaced.png) |

| Note window | Switch note finds a word in the text | Light |
| --- | --- | --- |
| ![Find in the note window](screenshots/notes-find-restore/tablet-window.png) | ![Switch note](screenshots/notes-find-restore/tablet-switch.png) | ![Find bar in light mode](screenshots/notes-find-restore/light-find.png) |

| Phone, find | Phone, replace | Phone, 200% font | Replace, 200% font | Deleted notes, 200% font | Android 8 |
| --- | --- | --- | --- | --- | --- |
| ![Find on a phone](screenshots/notes-find-restore/phone-find.png) | ![Replace on a phone](screenshots/notes-find-restore/phone-replace.png) | ![Find in large text](screenshots/notes-find-restore/phone-200-find.png) | ![Replace in large text](screenshots/notes-find-restore/phone-200-replace.png) | ![Deleted notes in large text](screenshots/notes-find-restore/phone-200-deleted.png) | ![Find on Android 8](screenshots/notes-find-restore/api26-find.png) |

| Delete | Recently deleted notes | Actions | Erase now |
| --- | --- | --- | --- |
| ![Delete question](screenshots/notes-find-restore/tablet-delete.png) | ![Deleted notes](screenshots/notes-find-restore/tablet-deleted.png) | ![Actions for a deleted note](screenshots/notes-find-restore/tablet-actions.png) | ![Erase question](screenshots/notes-find-restore/tablet-erase.png) |

A note saved by the build before this one opened unchanged after the update.

The writing captures are of the debug build at `ba88e462`. The tablet is an API 36 emulator, the phone is the same emulator at 1080×2340 and 420 dpi, and Android 8 is an API 26 phone emulator, captured with the earlier build `b11fa857`. "Weekend trip" was imported through the system file picker and "Shopping" was typed, not seeded.

| Tablet | A list typed with Enter and Tab | The same note after a forced stop |
| --- | --- | --- |
| ![Styled note](screenshots/notes-editing/tablet-note.png) | ![Typed list](screenshots/notes-editing/tablet-typed.png) | ![Recovered note](screenshots/notes-editing/tablet-after-kill.png) |

| Phone, Enter and a word on the on-screen keyboard | Heading menu | Bar hidden | Phone, 200% font | Bar hidden, 200% font | Android 8 |
| --- | --- | --- | --- | --- | --- |
| ![List continued on a phone](screenshots/notes-editing/phone-composing.png) | ![Heading menu](screenshots/notes-editing/phone-heading.png) | ![Word count](screenshots/notes-editing/phone-collapsed.png) | ![Large text](screenshots/notes-editing/phone-200-note.png) | ![Word count in large text](screenshots/notes-editing/phone-200-count.png) | ![Android 8](screenshots/notes-editing/api26.png) |

| Note window | Note options |
| --- | --- |
| ![Note window](screenshots/notes-editing/tablet-window.png) | ![Note options](screenshots/notes-editing/tablet-menu.png) |

Composing Chinese, Japanese and Korean was tested by sending the same calls a keyboard makes. English was also typed on the real Gboard, on API 36 and API 26. No real Chinese, Japanese or Korean keyboard was used.

The preview, import and split screen are unchanged and were captured with the version before this one:

| Preview | Import report | Quote, table, code, HTML and image |
| --- | --- | --- |
| ![Rendered note](screenshots/notes/tablet-preview-ticked.png) | ![Import report](screenshots/notes/tablet-import-report.png) | ![Other blocks](screenshots/notes/phone-preview-blocks.png) |

Freeform windows were not checked, because the emulator did not offer them.
