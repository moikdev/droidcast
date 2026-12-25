# Import from Tinycast or Raycast

Bring notes, quicklinks, snippets, text clips, aliases, favorites and launcher ranking over from a Mac. Tracked in [#24](https://github.com/moikdev/droidcast/issues/24).

1. On the Mac, export a backup from Tinycast (`.tinycast`) or your data from Raycast 2 (`.rayconfig`), and copy the file to the device.
2. In Droidcast, open **Settings → Backup → Choose backup to preview…**, or run **Import Droidcast backup** from the palette.
3. For a Raycast export, enter the password you chose in Raycast.
4. Check the preview. **Show what is not imported** counts everything left out, says why, and names the first 200 of each kind. Pick categories, choose merge or replace, then apply.

Nothing is saved before you apply. Importing the same file twice adds nothing the second time.

To move only quicklinks or snippets, in either direction, use [separate files](ITEM-FILES.md).

## What comes across

| In the file | Tinycast | Raycast 2 |
| --- | --- | --- |
| Notes | Yes. An untitled note takes its first line as the title | Not in the export |
| Quicklinks | Web links and app links such as `mailto:`, with their [placeholders](QUICKLINKS.md#placeholders), [icon](ITEM-FILES.md#icons) and whether main search shows them | Same, with their icon |
| Snippets | Yes, with keywords and pins | Yes, with keywords |
| Text clips | The pinned and newest 100 | Same |
| Aliases | For imported items and commands Droidcast also has | For built-in commands Droidcast also has |
| Favorites | Same. They become pins | Same |
| Launcher ranking | An approximate use count | Not in the export |

Your own data wins when merging. An alias already in use here stays where it is and is listed. Clips that don't fit beside your saved ones are listed too.

## Always left out

- Extensions, their data, sign-ins and preferences. Custom commands and scripts. An import never runs anything and never grants a permission.
- Mac keyboard shortcuts, app settings, window layouts, images and files on the clipboard, and emoji and calculator history.
- Links Droidcast's quicklinks refuse, such as folder paths and `javascript:`.
- The Mac app a quicklink opened in, and Tinycast's "show confirmation" setting for a snippet.
- Items turned off in Tinycast.

## How the file is read

The file type is decided by its content, not its name. Reading happens in the background and can be cancelled, also while the app that holds the file doesn't answer. Archive entries are never written to storage, and entries with unsafe paths or links make the whole file fail. A damaged, cut-off or unsupported file changes nothing. So does a file that needs more memory than the device has.

The password is used once in memory. It is not saved or logged, and the field empties after each attempt.

| Limit | Value |
| --- | --- |
| `.tinycast` file | 256 MiB, 50,000 entries, 512 bytes per path |
| `.rayconfig` file | 32 MiB |
| Unpacked size | 512 MiB |
| JSON nesting | 64 levels |
| One text | 131,072 characters |
| Notes, quicklinks, snippets | 2,000 of each |
| All imported text | 4 MiB |

A Raycast export is encrypted and authenticated, so a changed file is refused. A `.tinycast` file has no checksum or signature. Droidcast catches broken structure and missing items, but can't tell whether someone edited the text inside.

## Not implemented

- Raycast 1 exports, and Tinycast formats other than 2.
- Uncompressed archives, and archives compressed with anything but LZFSE. Within LZFSE, the older `bvx1` block type is refused with a message. Apple's current encoder doesn't write it.
- Raycast aliases for quicklinks, snippets and extensions. The format of those command ids isn't known.
- Writing either format. Quicklinks and snippets can be [exported as separate files](ITEM-FILES.md) instead.

## Verified on Android

**These checks used synthetic files, never a real Tinycast or Raycast export.** [`make.mjs`](../test-fixtures/import/make.mjs) builds them from the format in Tinycast's source, and Apple's own framework on macOS packs the `.tinycast` archives. The app and Raycast may write something those files don't cover.

Captures come from the real app on `Tinycast_Tablet_API_36` emulators (API 36), debug build of `0825036`, driven through Android's own file picker. Phone captures use the same emulators at 1080×2340 and 420 dpi. The fixture files were copied to Downloads first. The device tests also pass on Android 8 (`Tinycast_Phone_API_26`), which covers reading both formats and Raycast's encryption there. Versions in between were not tried.

The two previews and the three lists of what is left out are from a later build, on 25 December 2026, with app links and more placeholders in quicklinks. The other captures are older and may show smaller counts.

| Raycast password | Raycast preview | Tinycast preview |
| --- | --- | --- |
| ![Password prompt](screenshots/foreign-import/tablet-password.png) | ![Raycast preview](screenshots/foreign-import/tablet-raycast.png) | ![Tinycast preview](screenshots/foreign-import/tablet-tinycast.png) |

| What is left out | After applying | An imported alias |
| --- | --- | --- |
| ![Skipped items and reasons](screenshots/foreign-import/tablet-skipped.png) | ![Applied counts](screenshots/foreign-import/tablet-applied.png) | ![Quicklink found by its imported alias](screenshots/foreign-import/tablet-alias.png) |

| Phone, wrong password | Phone, left out | Phone, 200% font | Left out, 200% font |
| --- | --- | --- | --- |
| ![Wrong password](screenshots/foreign-import/phone-wrong-password.png) | ![Skipped items on a phone](screenshots/foreign-import/phone-skipped.png) | ![Password prompt at 200%](screenshots/foreign-import/phone200-password.png) | ![Skipped items at 200%](screenshots/foreign-import/phone200-skipped.png) |
