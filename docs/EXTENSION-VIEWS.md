# Extension views on Android

Droidcast runs a Raycast Store bundle in the unchanged Tinycast runtime and draws its views with native Compose controls. This page lists what each part of the public `@raycast/api` UI surface does today. It covers views only; host APIs are tracked in [#7](https://github.com/moikdev/droidcast/issues/7).

## Inventory

| Surface | Works | Missing or different |
| --- | --- | --- |
| `List` | Sections with titles, icons, text/tag/date/icon accessories, search-bar dropdown with stored choice, search in titles, subtitles and keywords, controlled `searchText` and `selectedItemId`, automatic pagination, item detail, empty view, tooltips, Quick Look | Search finds the typed text as it is and keeps the extension's order: Raycast puts better matches first. Loading rows show a progress bar, not placeholders |
| `Grid` | Per-section `columns`, `aspectRatio`, `fit` and `inset`, item accessory icon, dropdown, automatic pagination, empty view, tooltips, Quick Look | Columns are reduced when a cell would be narrower than 82 dp |
| `Detail` | CommonMark, tables, images, link titles, math as text, metadata labels, links and tags. HTML comments are left out, except one that starts a line with other text after it: Markdown reads that whole line as HTML. A picture with a line to itself is drawn at its own size, one between words at the height of the text | Other HTML is shown as code. A formula with no plain-text form (matrices, unusual macros) shows its TeX source and says so |
| `Form` | All eight fields, description title, link accessory, dropdown sections, inline errors, submit blocked while a field has an error, drafts, `storeValue`, `focus()` and `reset()` from code, dropdown item icons | Markdown toolbar. Tag picker items show no icon |
| `ActionPanel` | Sections, nested submenus with `onOpen`, icons, destructive tint, shortcuts, Ctrl+Enter for the second action or a form's submit, `Action.PickDate`, `Action.ToggleQuickLook` | A submenu's `onSearchTextChange` and `autoFocus` are ignored |
| `Icon` | Every name in the bundled runtime, drawn with Material Symbols; `Number00`–`Number99` as text | Shapes differ from Raycast's. The two Raycast logos show a neutral apps icon |
| `Image` | Package, `data:` and HTTPS sources; PNG, JPEG, GIF, WebP and static SVG; light/dark sources, `@dark` files in dark mode, both masks, tint, fallback | GIF, WebP and SVG do not move. `fileIcon` says it is unavailable |
| `Color` | Named colors, light/dark pairs, hex, `rgb()` and `hsl()`. Text and icon colors are shifted when they are hard to read on the palette, unless `adjustContrast` is `false` | Other CSS color functions |
| `MenuBarExtra` | — | A view that renders it says that Droidcast cannot show it |

## Keys and touch

- Raycast's Command becomes Ctrl and Option becomes Alt. A shortcut is not shown, and does nothing, when it would take a key from typing or from Ctrl+A, C, V, X, Z, K, L or P, or when it needs both Command and Control. If two actions ask for the same keys, the first one gets them.
- Ctrl+Enter submits a form once and leaves it open unless the extension closes it.
- Every action and submenu is also in the **Actions** menu. Back or Escape leaves a submenu first, then the menu. The menu stays with the item it was opened on when results move, and closes if that item goes away.
- Ctrl+P opens the search-bar dropdown. On a phone, or with large text, the dropdown sits under the search field. A grid's result count, **Load more** and dropdown use a second line when they do not fit on one.
- A grid stays where you scrolled it when the keyboard opens, also after you return from its preferences. Until you scroll, it keeps the selected cell in view.
- The next page loads when the end of the results is close. **Load more** stays for a page that did not arrive. While you filter results on the device, pages load only when you ask.
- A list of thousands of items with many actions each can be tens of megabytes on Android. Droidcast draws only the newest state of a view, and reads the actions of an item in a large view when you select it.
- Rotating the device, resizing the window or a change of the system's dark mode starts the open command again. The search text, the selection, open menus and unsent form entries are lost.
- A link's title is shown under its paragraph, because there is no hover on touch.

## Drafts and remembered values

A form with `enableDrafts` keeps what you typed when you leave it without submitting. The launcher then shows it under **Drafts**, with the first texts you typed. Opening that row brings the values back; the command's own row starts a new form. Submitting the opened draft removes it, and so do **Delete draft** in the row's actions and uninstalling the extension.

- Only the first screen of a command keeps a draft, as in Raycast. A form that a command pushed on top does not, and a command that returns to the launcher itself with `popToRoot` leaves none.
- A command keeps one draft. Submitting a new form leaves an older draft alone, but leaving that form unsent replaces the older draft.
- The draft is also written when Droidcast goes to the background, because Android may end the app there.
- The command receives the values as `draftValues`. Raycast leaves it to the extension to put them back into its fields. Some extensions ask for drafts and never read them, so Droidcast also uses the draft as the starting value of fields with the same `id`. A field whose `value` the extension controls shows what the extension gives it.
- A field with `storeValue` opens with the value of the last submission. A controlled `value` wins, then a draft, then the remembered value, then `defaultValue`. `onChange` is not called for a value that was only put back.
- A kept value is ignored when an update of the extension gave its `id` to another kind of field.
- `focus()` scrolls to a field and focuses it, including [a dropdown](screenshots/extension-view-gaps/after-tablet-focused-dropdown.png) on touch.
- `reset()` returns to the value the field opened with. It does nothing for a field whose `value` the extension controls.
- If a remembered dropdown choice is no longer offered, the field says “Selection unavailable” until you choose another.

Both are kept in the extension's private storage on the device. They are not in backups or logs. Password fields are never stored. A draft, or the remembered values of one command, may hold 256 KB of text; a longer draft is not kept, and Droidcast says so.

## Tooltips and Quick Look

A tooltip opens after resting a mouse or stylus on the text or icon it explains. On touch, hold a row or grid cell to see all its tooltips together; holding does not open or select the row. The next touch closes the tooltip and still reaches what is under it. TalkBack reads each tooltip after its text, so it does not depend on the bubble.

`Action.ToggleQuickLook` opens the item's `quickLook` file in Droidcast's own [file preview](FILE-PREVIEWS.md). Ctrl+Y opens and closes it, unless the extension chose other keys; Escape and Back close it too. An extension can only show files in its own package and data folder. Any other path gives a message instead of the file.

## Images

A picture can come from HTTPS, from `data:`, from the extension's package, or from its own data folder, where some extensions save pictures they draw. Color Hunt is one: every palette used to say “Image unavailable” ([before](screenshots/extension-pictures/tablet-before.png), [after](screenshots/extension-pictures/tablet-after.png)). Files of other extensions are refused. When the command renders again, its files are read again, so a picture it drew anew under the same name replaces the old one.

All decoding runs on four worker threads that belong to the running command. Leaving the command, scrolling an image away or replacing it cancels the work.

| Limit | Value |
| --- | --- |
| Encoded file | 2 MiB; 256 KiB for SVG |
| Decoded bitmap | 1024 px on the longest edge; 128–512 px for icons and grid cells |
| Memory cache | 16 MiB or 256 images |
| Time | 15 seconds per image, 5 seconds to connect or read |
| Network | HTTPS only, at most three redirects |

SVG files are checked before they are drawn. Scripts, external references, embedded images, animation, filters, patterns, alpha masks and text that hangs from its position are refused and the image counts as unavailable, so the extension's fallback is used. References inside the file may not loop, and what they expand to is limited, so a small file cannot ask for unbounded work. Of 260 logos from the svgl library, 248 pass; the rest use filters, blend modes, alpha masks, patterns or references to something missing.

## What was run

The captures compare the base `c39adfc7` with this branch on `Tinycast_Tablet_API_36` emulators at tablet size, phone size (1080 × 2340, 420 dpi) and phone size with 200% text. The fixture bundle was placed in the app's extension folder; the Store bundles were installed through the Store screen and need no account.

| Store bundle | Command | Before | Now |
| --- | --- | --- | --- |
| `1weiho/svgl` | Search SVG Logos | Every logo said "Image unavailable" | Logos are drawn |
| `thomas/hacker-news` | Hacker News | "No results", because the topic dropdown was missing | Stories, rank images, scores and the topic dropdown |
| `Alex_/http-status-codes` | Search HTTP Status Codes | A flat list | Sections and colored icons |
| `vimtor/wikipedia` | Search Page | Titles only, with the same icon on every action | Thumbnails, language dropdown, grouped actions with icons and keys |

These runs show that those views draw. They do not certify every action in those extensions.

### Drafts, remembered values, tooltips and Quick Look

These captures compare the base `3c2438ed` with this work on Android 16 (API 36) tablet emulators, at the same three sizes. Mood Tracker was installed through the Store screen and used by touch and keyboard. The other captures use an owned fixture bundle that was placed in the app's extension folder.

| `vyacheslav/mood`, Record Mood | Before | Now |
| --- | --- | --- |
| Choose Happy, type a note, go back | [No trace of it](screenshots/extension-view-gaps/before-mood-launcher.png) | [A row under Drafts](screenshots/extension-view-gaps/after-mood-launcher.png) |
| Open it again | [Neutral, no note](screenshots/extension-view-gaps/before-mood-reopened.png) | [Happy and the note](screenshots/extension-view-gaps/after-mood-reopened.png) |
| Submit, then open the command | [Neutral](screenshots/extension-view-gaps/before-mood-next-time.png) | [Happy is remembered, the note is not, and the draft is gone](screenshots/extension-view-gaps/after-mood-next-time.png) |
| Open the Mood dropdown | [Names only](screenshots/extension-view-gaps/before-mood-options.png) | [Each option with its emoji](screenshots/extension-view-gaps/after-mood-options.png) |

Record Mood asks for drafts but never reads `draftValues`, so its values come back only because Droidcast fills the fields itself.

| Fixture | Before | Now |
| --- | --- | --- |
| Dropdown icons | [Tablet](screenshots/extension-view-gaps/before-tablet-dropdown.png) | [Tablet](screenshots/extension-view-gaps/after-tablet-dropdown.png), [phone](screenshots/extension-view-gaps/after-phone-dropdown.png), [200% text](screenshots/extension-view-gaps/after-phone200-dropdown.png) |
| Holding a row | [Tablet](screenshots/extension-view-gaps/before-tablet-tooltip.png) | [Tablet](screenshots/extension-view-gaps/after-tablet-tooltip.png), [phone](screenshots/extension-view-gaps/after-phone-tooltip.png), [200% text](screenshots/extension-view-gaps/after-phone200-tooltip.png), [grid](screenshots/extension-view-gaps/after-tablet-tooltip-grid.png), [mouse](screenshots/extension-view-gaps/after-tablet-tooltip-hover.png) |
| Ctrl+Y | [Nothing](screenshots/extension-view-gaps/before-tablet-quick-look.png) | [Tablet](screenshots/extension-view-gaps/after-tablet-quick-look.png), [phone](screenshots/extension-view-gaps/after-phone-quick-look.png), [200% text](screenshots/extension-view-gaps/after-phone200-quick-look.png), [a file it may not read](screenshots/extension-view-gaps/after-phone200-quick-look-refused.png) |

The mouse was simulated by the test, and TalkBack text was checked in the semantics, not by listening. Extensions still do not start on a device whose WebView is too old for the bundled runtime, such as Android 8 with WebView 58, so none of this could run there.

## Icon artwork

Raycast's icon artwork is proprietary and is not included. Icons come from Google's Material Symbols Rounded (Apache-2.0) and are matched by name in [`raycast-icon-map.tsv`](../third_party/material-symbols/raycast-icon-map.tsv). `scripts/generate-extension-icons.py` rebuilds the bundled table from a pinned revision, and a unit test fails if the runtime gains a name without artwork.
