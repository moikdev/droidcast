# Extension views on Android

Droidcast runs a Raycast Store bundle in the unchanged Tinycast runtime and draws its views with native Compose controls. This page lists what each part of the public `@raycast/api` UI surface does today. It covers views only; host APIs are tracked in [#7](https://github.com/moikdev/droidcast/issues/7).

## Inventory

| Surface | Works | Missing or different |
| --- | --- | --- |
| `List` | Sections with titles, icons, text/tag/date/icon accessories, search-bar dropdown with stored choice, controlled `searchText` and `selectedItemId`, automatic pagination, item detail, empty view | Tooltips of icons and accessories are spoken by TalkBack but not shown; tooltips of titles and subtitles are ignored. `quickLook` is ignored. Loading rows show a progress bar, not placeholders |
| `Grid` | Per-section `columns`, `aspectRatio`, `fit` and `inset`, item accessory icon, dropdown, automatic pagination, empty view | Columns are reduced when a cell would be narrower than 82 dp |
| `Detail` | CommonMark, tables, images, link titles, math as text, metadata labels, links and tags | A formula with no plain-text form (matrices, unusual macros) shows its TeX source and says so |
| `Form` | All eight fields, description title, link accessory, dropdown sections, inline errors, submit blocked while a field has an error | Drafts, `storeValue`, Markdown toolbar, dropdown item icons, and `focus()` from code |
| `ActionPanel` | Sections, nested submenus with `onOpen`, icons, destructive tint, shortcuts, Ctrl+Enter for the second action or a form's submit, `Action.PickDate` | A submenu's `onSearchTextChange` and `autoFocus` are ignored |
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
- Rotating the device, resizing the window or a change of the system's dark mode starts the open command again. The search text, the selection, open menus and unsent form entries are lost.
- A link's title is shown under its paragraph, because there is no hover on touch.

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

## Icon artwork

Raycast's icon artwork is proprietary and is not included. Icons come from Google's Material Symbols Rounded (Apache-2.0) and are matched by name in [`raycast-icon-map.tsv`](../third_party/material-symbols/raycast-icon-map.tsv). `scripts/generate-extension-icons.py` rebuilds the bundled table from a pinned revision, and a unit test fails if the runtime gains a name without artwork.
