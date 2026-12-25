# File previews and matching

Previews, file actions, matching rules and the optional text search for [selected folders](FOLDER-SEARCH.md) and recent documents. Ported in part from Tinycast's file search (AGPL-3.0).

## Preview

In **Files**, a screen at least 700dp wide shows the selected file beside the results. A tap selects a row and a second tap opens it, like a click and a double click in Tinycast. On a phone a tap opens the file, and **Actions → Preview** shows the preview on a page of its own. The page works on wide screens too.

| File | Shown as |
| --- | --- |
| Image | The picture, turned the way the camera recorded it |
| PDF | One page at a time, with Previous and Next. A damaged page says so and the others stay reachable |
| Text and code | The first 256 KB. A file counts as text when that part is UTF-8 and holds no NUL byte |
| Audio and video | A player that starts only when you press Play. It stops when the preview closes or the app is paused |
| Folder or anything else | Its icon |

Below it are Name, Where, Type, Size and Modified, as far as the storage app reports them.

On the preview page: Up and Down scroll, Page Up and Page Down turn PDF pages, Enter opens the file, Escape goes back.

Reads happen off the main thread, one selection at a time, for up to 10 seconds. Moving to another file cancels the read, and a late answer is dropped. When you come back to Droidcast, a file that changed or disappeared in the meantime is read again. Pictures and pages are decoded to at most 1,600 pixels a side. Images above 200 megapixels are refused, and so are smaller ones that could need more memory than Android has free (4 bytes a pixel). A storage app that can only stream a file gets a temporary private copy of up to 64 MB, deleted as soon as it is open. Damaged, moved, password-protected and no longer readable files each say so.

Only files on Android's own device storage load by themselves beside the results. For other storage apps the pane asks first, because showing a file may download it. Audio and video play straight from the storage app, so from one that can only stream they may show "This file can't be played."

## Actions

Open, Preview, Open containing folder, Share, Copy file, Copy name, Copy path and Pin. Copy file puts a link on the clipboard, and Android lets the app that pastes it read that one file. Share and Copy file ask the storage app about the file first. Starting something else or leaving Droidcast cancels them. Copy path gives the `/storage/...` path when Android's storage reveals it, otherwise the path below the chosen folder. Open containing folder uses Android's document picker and appears for indexed files.

There is no Delete. Droidcast asks for read access to folders only, and deleting would need write access.

## Matching

Accents and case do not matter. Every word must match. Names come first, in Tinycast's order: the exact name, then matches at the start of the name or of a word, then matches inside a word, with shorter names ahead. After those come files whose folders supply the missing words, so `invoices march` finds `Invoices/march.pdf`. One word also lists what is inside a folder whose name starts with it, which Tinycast does not do.

In main search, up to five files follow the other results, for searches of three characters or more.

## What is left out

**Settings → Folders** has **Include hidden files**, off at first, and **Ignored files and folders**. The list starts with common build and cache folders. You can remove any of them, add your own names or patterns, and restore the defaults. A matching folder is skipped with everything in it. Changing a rule refreshes the index.

These rules are the `FILE_RULES` category in a [backup](BACKUP.md). They are not in the [settings file](SETTINGS-FILE.md).

## Search inside text files

Off until you turn it on. It then reads the first 64 KB of each text file in the chosen folders and keeps a private copy to search, up to 2,000 files and 8 million characters, newest files first. One refresh reads for at most two minutes, and the next one continues. A search needs at least three characters. Files found this way are listed under **Found in text**. If the copy is missing or damaged, Files says that text could not be searched, and the next refresh makes a new one.

Only files on Android's own device storage are read, so nothing is downloaded. The copy stays in private app storage, is never logged or backed up, and is deleted when you turn the option off or turn folder search off. Removing a folder deletes the whole copy, and the next refresh rebuilds it for the folders that remain. Losing access to a folder deletes its part. The option itself is not in backups, because it is a choice about this device.

## Not done

- Cloud storage apps have not been tested. The waiting state for them is tested with a small storage app in the test APK.
- No thumbnails in the result list, dragging out, or Quick Look equivalent.
- No previews of office documents, archives or fonts.
- Text search has no stemming, ranking by relevance or highlighted matches, and reads nothing past 64 KB.
- Android's storage app can take longer than the existing 5 second limit to list a folder with thousands of files. Droidcast then reports that the provider took too long. On the emulator a folder with 2,500 new files failed on the first refresh, before and after this change. In this build the next refresh listed them all.
- The index does not watch folders. Refresh checks for changes.

## Checks

`FilePreviewDeviceTest` reads images, PDFs, audio, text and folders through a test storage provider, including damaged, missing, revoked, stuck, endless and very large files. It also picks a real folder through Android's picker and covers the pane, the preview page and its keys, the actions, a paste from another app, sharing, playback stopping, main search, a file that changes while Droidcast is away, text search and its private copy, ignore rules, and rebuilding an index from an earlier version. It needs Android 12 or later. On an Android 8 emulator the picker, previews and video playback were checked from screenshots of the running app.

Captures are in [screenshots/file-previews](screenshots/file-previews). The folder in them holds made-up sample files.
